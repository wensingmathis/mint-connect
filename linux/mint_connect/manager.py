"""Cycle de vie des sessions et dispatch des fonctionnalités Mint Connect."""
from __future__ import annotations

import hashlib
import hmac
import os
import socket
import tempfile
import threading
import time
import uuid
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

from . import __version__
from .crypto import Identity, certificates_match, verification_code
from .desktop import DesktopAdapter, DesktopError
from .discovery import DiscoveredDevice, DiscoveryService
from .protocol import (PacketStream, ProtocolError, encode_packet, make_packet,
                       safe_filename, sanitize_device_name, valid_device_id)
from .store import DeviceRecord, DeviceStore, SettingsStore
from .transport import TlsChannel, TransportError


CAPABILITIES = [
    "mintconnect.ping", "mintconnect.battery", "mintconnect.clipboard",
    "mintconnect.notification", "mintconnect.media", "mintconnect.media.request",
    "mintconnect.remote", "mintconnect.file", "mintconnect.find_phone",
    "mintconnect.volume", "mintconnect.command",
]


@dataclass
class Connection:
    channel: TlsChannel
    stream: PacketStream
    address: str
    port: int
    server_side: bool
    device_id: str = ""
    peer_name: str = "Appareil"
    peer_type: str = "phone"
    write_lock: threading.Lock = None  # type: ignore[assignment]

    def __post_init__(self) -> None:
        if self.write_lock is None:
            self.write_lock = threading.Lock()

    def send_packet(self, packet: Dict[str, Any], payload_path: Optional[Path] = None,
                    progress: Optional[Callable[[int, int], None]] = None) -> None:
        # L'en-tête et son payload doivent rester contigus sur le flux TLS.
        try:
            with self.write_lock:
                self.channel.sendall(encode_packet(packet))
                if payload_path is not None:
                    size = packet.get("payloadSize", 0)
                    sent = 0
                    with payload_path.open("rb") as handle:
                        while sent < size:
                            chunk = handle.read(min(65536, size - sent))
                            if not chunk:
                                raise EOFError("fichier modifié pendant l'envoi")
                            self.channel.sendall(chunk)
                            sent += len(chunk)
                            if progress:
                                progress(sent, size)
        except Exception:
            # Après un en-tête de payload, impossible de réutiliser le flux si
            # l'envoi est incomplet : le fermer évite toute désynchronisation.
            self.channel.close()
            raise


class ConnectManager:
    def __init__(self, identity: Identity, store: DeviceStore, settings: SettingsStore,
                 desktop: Optional[DesktopAdapter] = None, host: str = "0.0.0.0",
                 tcp_port: int = 1716, udp_port: int = 1716, discovery: bool = True,
                 auto_reconnect: bool = True):
        self.identity = identity
        self.store = store
        self.settings = settings
        self.desktop = desktop or DesktopAdapter()
        self.host = host
        self.tcp_port = tcp_port
        self.udp_port = udp_port
        self.discovery_enabled = discovery
        self.auto_reconnect = auto_reconnect
        self._listen_socket: Optional[socket.socket] = None
        self._accept_thread: Optional[threading.Thread] = None
        self._discovery: Optional[DiscoveryService] = None
        self._running = threading.Event()
        self._connections: Dict[str, Connection] = {}
        self._connecting: set[str] = set()
        self._lock = threading.RLock()
        self._listeners: List[Callable[[str, Dict[str, Any]], None]] = []
        self._packet_counter = 0
        self._counter_lock = threading.Lock()
        self._pending_pairs: Dict[str, int] = {}
        self._incoming_pairs: Dict[str, Tuple[int, Connection]] = {}
        self._accepted_pairs: Dict[str, Tuple[int, Connection]] = {}
        self._confirmed_pairs: set[str] = set()
        self._pending_responses: Dict[str, int] = {}
        self._reconnect_timers: Dict[str, threading.Timer] = {}
        self._reconnect_attempts: Dict[str, int] = {}
        self._clipboard_times: Dict[str, int] = {}

    def add_listener(self, listener: Callable[[str, Dict[str, Any]], None]) -> None:
        self._listeners.append(listener)

    def emit(self, event: str, **data: Any) -> None:
        for listener in list(self._listeners):
            try:
                listener(event, data)
            except Exception as exc:
                # Un listener graphique ne doit jamais interrompre le réseau.
                print(f"mint-connect: listener {event}: {exc}")

    def _next_id(self) -> int:
        with self._counter_lock:
            self._packet_counter += 1
            return self._packet_counter

    def start(self) -> None:
        if self._running.is_set():
            return
        self._running.set()
        server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind((self.host, self.tcp_port))
        server.listen(20)
        server.settimeout(1.0)
        self._listen_socket = server
        self.tcp_port = server.getsockname()[1]
        self._accept_thread = threading.Thread(target=self._accept_loop, name="mint-connect-accept", daemon=True)
        self._accept_thread.start()
        if self.discovery_enabled:
            self._discovery = DiscoveryService(
                self.identity, port=self.udp_port, tcp_port=self.tcp_port,
                on_device=self._on_discovered,
            )
            self._discovery.start()
            self.udp_port = self._discovery.port
        self.emit("started", tcpPort=self.tcp_port, udpPort=self.udp_port)

    def stop(self) -> None:
        self._running.clear()
        if self._discovery:
            self._discovery.stop()
            self._discovery = None
        if self._listen_socket:
            try:
                self._listen_socket.close()
            except OSError:
                pass
            self._listen_socket = None
        with self._lock:
            connections = list(self._connections.values())
            self._connections.clear()
            timers = list(self._reconnect_timers.values())
            self._reconnect_timers.clear()
        for timer in timers:
            timer.cancel()
        for connection in connections:
            connection.channel.close()
        if self._accept_thread:
            self._accept_thread.join(timeout=2)
            self._accept_thread = None
        self.emit("stopped")

    def _accept_loop(self) -> None:
        while self._running.is_set():
            server = self._listen_socket
            if server is None:
                break
            try:
                raw, address = server.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            threading.Thread(target=self._handle_incoming, args=(raw, address),
                             name="mint-connect-incoming", daemon=True).start()

    def _handle_incoming(self, raw: socket.socket, address: Tuple[str, int]) -> None:
        channel: Optional[TlsChannel] = None
        try:
            channel = TlsChannel(raw, self.identity, self.store, expected_peer_id=None,
                                 server_side=True).handshake()
            connection = Connection(channel, PacketStream(channel.recv), address[0], address[1], True)
            self._run_connection(connection)
        except (OSError, EOFError, TransportError, ProtocolError) as exc:
            if channel:
                channel.close()
            else:
                try:
                    raw.close()
                except OSError:
                    pass
            self.emit("connection_error", address=address[0], error=str(exc))

    def _on_discovered(self, device: DiscoveredDevice) -> None:
        if not self._running.is_set() or device.device_id == self.identity.device_id:
            return
        old = self.store.get(device.device_id)
        record = DeviceRecord(device.device_id, device.name, device.device_type,
                              old.fingerprint if old else "", old.paired if old else False,
                              old.capabilities if old else [], device.address, device.port, time.time())
        self.store.upsert(record)
        self.emit("discovered", device=record.to_dict())
        if device.device_id not in self._connections and device.device_id not in self._connecting:
            threading.Thread(target=self._connect_guarded, args=(device.device_id, device.address, device.port),
                             name="mint-connect-discover", daemon=True).start()

    def _connect_guarded(self, device_id: str, address: str, port: int) -> None:
        try:
            self.connect_to(device_id, address, port)
        except (OSError, EOFError, TransportError, ProtocolError) as exc:
            self.emit("connection_error", deviceId=device_id, error=str(exc))

    def connect_to(self, device_id: str, address: str, port: int) -> Connection:
        if not valid_device_id(device_id) or device_id == self.identity.device_id:
            raise ProtocolError("appareil distant invalide")
        with self._lock:
            if device_id in self._connections:
                return self._connections[device_id]
            if device_id in self._connecting:
                raise RuntimeError("connexion déjà en cours")
            self._connecting.add(device_id)
        raw: Optional[socket.socket] = None
        channel: Optional[TlsChannel] = None
        try:
            raw = socket.create_connection((address, port), timeout=10)
            channel = TlsChannel(raw, self.identity, self.store, expected_peer_id=device_id,
                                 server_side=False).handshake()
            connection = Connection(channel, PacketStream(channel.recv), address, port, False,
                                    device_id=device_id)
            self._run_connection(connection, background=True)
            return connection
        except Exception:
            if channel:
                channel.close()
            elif raw:
                raw.close()
            raise
        finally:
            with self._lock:
                self._connecting.discard(device_id)
            record = self.store.get(device_id)
            if (self._running.is_set() and device_id not in self._connections and
                    self.auto_reconnect and record and record.paired):
                self._schedule_reconnect(device_id)

    def _identity_body(self, target: Optional[str] = None) -> Dict[str, Any]:
        body: Dict[str, Any] = {
            "deviceId": self.identity.device_id,
            "protocolVersion": 1,
            "deviceName": self.identity.name,
            "deviceType": self.identity.device_type,
            "tcpPort": self.tcp_port,
            "incomingCapabilities": CAPABILITIES,
            "outgoingCapabilities": CAPABILITIES,
            "application": "Mint Connect",
            "version": __version__,
        }
        if target:
            body["targetDeviceId"] = target
            body["targetProtocolVersion"] = 1
        return body

    def _run_connection(self, connection: Connection, background: bool = False) -> None:
        channel = connection.channel
        # Les deux côtés envoient d'abord leur identité chiffrée, puis la lisent.
        connection.send_packet(make_packet("mintconnect.identity", self._identity_body(
            connection.device_id or None), self._next_id()))
        remote = connection.stream.read_packet()
        if remote["type"] != "mintconnect.identity":
            raise ProtocolError("identité chiffrée attendue")
        body = remote["body"]
        remote_id = body.get("deviceId")
        if not valid_device_id(remote_id) or remote_id == self.identity.device_id or body.get("protocolVersion") != 1:
            raise ProtocolError("identité distante invalide")
        if body.get("targetDeviceId") and body["targetDeviceId"] != self.identity.device_id:
            raise ProtocolError("identité destinée à un autre appareil")
        if connection.device_id and remote_id != connection.device_id:
            raise ProtocolError("identité distante inattendue")
        if channel.peer_common_name != remote_id:
            raise TransportError("CN du certificat différent de l'identité chiffrée")
        record = self.store.get(remote_id)
        if record and record.paired:
            if not record.fingerprint or not certificates_match(record.fingerprint, channel.peer_certificate_der or b""):
                raise TransportError("certificat différent du pair associé")
        connection.device_id = remote_id
        connection.peer_name = sanitize_device_name(body.get("deviceName"))
        connection.peer_type = str(body.get("deviceType", "phone"))
        advertised_port = body.get("tcpPort")
        if isinstance(advertised_port, int) and not isinstance(advertised_port, bool) and 1 <= advertised_port <= 65535:
            connection.port = advertised_port
        capabilities = body.get("incomingCapabilities", [])
        if not isinstance(capabilities, list):
            capabilities = []
        paired = bool(record and record.paired and record.fingerprint and
                      certificates_match(record.fingerprint, channel.peer_certificate_der or b""))
        self.store.upsert(DeviceRecord(remote_id, connection.peer_name, connection.peer_type,
                                       channel.peer_fingerprint or "", paired, capabilities,
                                       connection.address, connection.port, time.time()))
        with self._lock:
            previous = self._connections.get(remote_id)
            self._connections[remote_id] = connection
        if previous and previous is not connection:
            previous.channel.close()
        self._reconnect_attempts.pop(remote_id, None)
        self.emit("connected", deviceId=remote_id, name=connection.peer_name,
                  deviceType=connection.peer_type, paired=paired,
                  fingerprint=connection.channel.peer_fingerprint)
        if paired:
            self.publish_media_state()
        if background:
            threading.Thread(target=self._read_and_cleanup, args=(connection, paired),
                             name="mint-connect-reader", daemon=True).start()
        else:
            self._read_and_cleanup(connection, paired)

    def _read_and_cleanup(self, connection: Connection, paired: bool) -> None:
        remote_id = connection.device_id
        try:
            self._read_loop(connection)
        except (EOFError, OSError, TransportError, ProtocolError) as exc:
            self.emit("connection_closed", deviceId=remote_id, error=str(exc))
        finally:
            with self._lock:
                if self._connections.get(remote_id) is connection:
                    self._connections.pop(remote_id, None)
            connection.channel.close()
            self.emit("disconnected", deviceId=remote_id)
            # L'association peut avoir été acceptée après l'établissement initial.
            paired_now = self._is_paired(connection)
            if paired_now and self.auto_reconnect and self._running.is_set():
                self._schedule_reconnect(remote_id)

    def _read_loop(self, connection: Connection) -> None:
        while self._running.is_set():
            packet = connection.stream.read_packet()
            packet_type = packet["type"]
            payload_size = packet.get("payloadSize", 0)
            if packet_type == "mintconnect.file":
                self._receive_file(connection, packet, connection.stream)
                continue
            if payload_size:
                connection.stream.discard_exact(payload_size)
            self._handle_packet(connection, packet)

    def _is_paired(self, connection: Connection) -> bool:
        record = self.store.get(connection.device_id)
        return bool(record and record.paired and record.fingerprint and connection.channel.peer_fingerprint and
                    hmac.compare_digest(record.fingerprint.lower(), connection.channel.peer_fingerprint.lower()))

    def _plugin_allowed(self, connection: Connection, plugin: str) -> bool:
        record = self.store.get(connection.device_id)
        return bool(record and plugin not in record.disabled_plugins)

    def set_device_permissions(self, device_id: str, disabled_plugins: List[str]) -> None:
        self.store.set_disabled_plugins(device_id, disabled_plugins)
        self.emit("permissions_changed", deviceId=device_id, disabledPlugins=disabled_plugins)

    def _handle_packet(self, connection: Connection, packet: Dict[str, Any]) -> None:
        packet_type = packet["type"]
        body = packet["body"]
        if packet_type == "mintconnect.pair":
            self._handle_pair(connection, body)
            return
        if not self._is_paired(connection):
            self.emit("rejected", deviceId=connection.device_id, packetType=packet_type,
                      reason="association requise")
            return
        plugin = packet_type.split(".")[1] if packet_type.startswith("mintconnect.") and "." in packet_type else ""
        if plugin and not self._plugin_allowed(connection, plugin):
            self.emit("rejected", deviceId=connection.device_id, packetType=packet_type,
                      reason=f"plugin {plugin} désactivé pour cet appareil")
            return
        if packet_type == "mintconnect.ping":
            self.emit("ping", deviceId=connection.device_id, message=str(body.get("message", "")))
            if not body.get("reply"):
                self._send_on(connection, "mintconnect.ping", {"message": str(body.get("message", "")), "reply": True})
        elif packet_type == "mintconnect.clipboard":
            self._receive_clipboard(connection, body)
        elif packet_type == "mintconnect.notification":
            self._receive_notification(connection, body)
        elif packet_type == "mintconnect.battery":
            self.emit("battery", deviceId=connection.device_id, body=body)
        elif packet_type == "mintconnect.media":
            self.emit("media", deviceId=connection.device_id, body=body)
        elif packet_type == "mintconnect.media.request":
            self._receive_media_request(connection, body)
        elif packet_type == "mintconnect.remote":
            if not self.settings.get("remote_input_enabled"):
                self.emit("rejected", deviceId=connection.device_id, packetType=packet_type,
                          reason="entrée distante désactivée")
                return
            try:
                self.desktop.remote_action(body)
                self.emit("remote_executed", deviceId=connection.device_id)
            except DesktopError as exc:
                self.emit("error", deviceId=connection.device_id, error=str(exc))
        elif packet_type == "mintconnect.volume":
            try:
                self.desktop.set_volume(int(body.get("volume", 50)), body.get("muted"))
                self.emit("volume_changed", deviceId=connection.device_id, body=body)
            except (DesktopError, TypeError, ValueError) as exc:
                self.emit("error", deviceId=connection.device_id, error=str(exc))
        elif packet_type == "mintconnect.find_phone":
            self.emit("find_phone", deviceId=connection.device_id)
        elif packet_type == "mintconnect.command":
            self._receive_command(connection, body)
        elif packet_type == "mintconnect.file.result":
            self.emit("file_result", deviceId=connection.device_id, body=body)
        elif packet_type == "mintconnect.command.result":
            self.emit("command_result", deviceId=connection.device_id, body=body)
        else:
            self.emit("packet_received", deviceId=connection.device_id, packetType=packet_type)

    def _send_on(self, connection: Connection, packet_type: str, body: Dict[str, Any]) -> None:
        connection.send_packet(make_packet(packet_type, body, self._next_id()))

    def _handle_pair(self, connection: Connection, body: Dict[str, Any]) -> None:
        requested = body.get("pair")
        if not isinstance(requested, bool):
            return
        device_id = connection.device_id
        if not requested:
            self._pending_pairs.pop(device_id, None)
            self._incoming_pairs.pop(device_id, None)
            self._accepted_pairs.pop(device_id, None)
            self._confirmed_pairs.discard(device_id)
            self._pending_responses.pop(device_id, None)
            if self.store.is_paired(device_id):
                self.store.set_unpaired(device_id)
            self.emit("unpaired", deviceId=device_id)
            return
        timestamp = body.get("timestamp")
        if not isinstance(timestamp, (int, float)) or isinstance(timestamp, bool) or abs(time.time() - timestamp) > 1800:
            self._send_on(connection, "mintconnect.pair", {"pair": False})
            return
        timestamp = int(timestamp)
        # Une réponse ne doit jamais être traitée comme une nouvelle demande ;
        # cela évite les échanges infinis de pair=true entre les deux pairs.
        if body.get("response") is True:
            if body.get("confirmed") is True:
                accepted = self._accepted_pairs.get(device_id)
                if accepted and accepted[0] == timestamp:
                    self._mark_paired(connection)
            elif self._pending_pairs.get(device_id) == timestamp:
                if device_id in self._confirmed_pairs:
                    self._confirm_outgoing(connection, timestamp)
                else:
                    # La réponse peut arriver avant la validation visuelle du
                    # demandeur ; la conserver sans associer prématurément.
                    self._pending_responses[device_id] = timestamp
            return
        if self._is_paired(connection):
            return
        if not connection.channel.peer_certificate_der:
            return
        self._incoming_pairs[device_id] = (timestamp, connection)
        try:
            code = verification_code(self.identity, connection.channel.peer_certificate_der, timestamp)
        except Exception:
            code = "--------"
        self.emit("pair_request", deviceId=device_id, name=connection.peer_name,
                  deviceType=connection.peer_type, timestamp=timestamp, verificationCode=code,
                  fingerprint=connection.channel.peer_fingerprint)

    def _mark_paired(self, connection: Connection) -> None:
        device_id = connection.device_id
        fingerprint = connection.channel.peer_fingerprint
        if not fingerprint:
            return
        self.store.mark_paired(device_id, connection.peer_name, connection.peer_type, fingerprint,
                               address=connection.address, port=connection.port)
        self._pending_pairs.pop(device_id, None)
        self._incoming_pairs.pop(device_id, None)
        self._accepted_pairs.pop(device_id, None)
        self._confirmed_pairs.discard(device_id)
        self._pending_responses.pop(device_id, None)
        self.emit("paired", deviceId=device_id, name=connection.peer_name, fingerprint=fingerprint)

    def _accept_incoming(self, connection: Connection, timestamp: int) -> None:
        device_id = connection.device_id
        self._incoming_pairs.pop(device_id, None)
        self._accepted_pairs[device_id] = (timestamp, connection)
        self._send_on(connection, "mintconnect.pair",
                      {"pair": True, "timestamp": timestamp, "response": True})
        self.emit("pair_accepted", deviceId=device_id, timestamp=timestamp)

    def _confirm_outgoing(self, connection: Connection, timestamp: int) -> None:
        # Le demandeur a validé le code : il envoie la confirmation finale, puis
        # ne devient fonctionnel qu'après cet échange ordonné.
        self._send_on(connection, "mintconnect.pair",
                      {"pair": True, "timestamp": timestamp, "response": True, "confirmed": True})
        self._mark_paired(connection)

    def request_pair(self, device_id: str) -> None:
        connection = self._connections.get(device_id)
        if not connection:
            raise RuntimeError("appareil non connecté")
        timestamp = int(time.time())
        self._pending_pairs[device_id] = timestamp
        self._confirmed_pairs.discard(device_id)
        self._pending_responses.pop(device_id, None)
        self._accepted_pairs.pop(device_id, None)
        self._send_on(connection, "mintconnect.pair", {"pair": True, "timestamp": timestamp})
        try:
            code = verification_code(self.identity, connection.channel.peer_certificate_der, timestamp)
        except Exception:
            code = "--------"
        self.emit("pair_request_sent", deviceId=device_id, timestamp=timestamp,
                  verificationCode=code, fingerprint=connection.channel.peer_fingerprint)

    def confirm_pair(self, device_id: str) -> None:
        """Valide visuellement le code côté demandeur avant de finaliser."""
        if device_id not in self._pending_pairs:
            raise RuntimeError("aucune demande d'association en attente")
        self._confirmed_pairs.add(device_id)
        response_timestamp = self._pending_responses.get(device_id)
        connection = self._connections.get(device_id)
        if response_timestamp is not None and connection:
            self._pending_responses.pop(device_id, None)
            self._confirm_outgoing(connection, response_timestamp)
        self.emit("pair_confirmed", deviceId=device_id)

    def cancel_pair_request(self, device_id: str) -> None:
        connection = self._connections.get(device_id)
        self._pending_pairs.pop(device_id, None)
        self._accepted_pairs.pop(device_id, None)
        self._confirmed_pairs.discard(device_id)
        self._pending_responses.pop(device_id, None)
        if connection:
            self._send_on(connection, "mintconnect.pair", {"pair": False})
        self.emit("pair_cancelled", deviceId=device_id)

    def accept_pair(self, device_id: str, timestamp: Optional[int] = None) -> None:
        incoming = self._incoming_pairs.get(device_id)
        if not incoming:
            raise RuntimeError("aucune demande d'association en attente")
        expected, connection = incoming
        if timestamp is not None and timestamp != expected:
            raise RuntimeError("timestamp d'association invalide")
        self._accept_incoming(connection, expected)

    def reject_pair(self, device_id: str) -> None:
        incoming = self._incoming_pairs.pop(device_id, None)
        if incoming:
            self._send_on(incoming[1], "mintconnect.pair", {"pair": False})
        self._pending_pairs.pop(device_id, None)
        self._accepted_pairs.pop(device_id, None)
        self._confirmed_pairs.discard(device_id)
        self._pending_responses.pop(device_id, None)
        self.emit("pair_rejected", deviceId=device_id)

    def unpair(self, device_id: str) -> None:
        connection = self._connections.get(device_id)
        if connection:
            self._send_on(connection, "mintconnect.pair", {"pair": False})
        self.store.set_unpaired(device_id)
        self._pending_pairs.pop(device_id, None)
        self._incoming_pairs.pop(device_id, None)
        self._accepted_pairs.pop(device_id, None)
        self._confirmed_pairs.discard(device_id)
        self._pending_responses.pop(device_id, None)
        self.emit("unpaired", deviceId=device_id)

    def _receive_clipboard(self, connection: Connection, body: Dict[str, Any]) -> None:
        if not self.settings.get("clipboard_enabled"):
            return
        content = body.get("content")
        if not isinstance(content, str) or len(content) > 1024 * 1024:
            return
        timestamp = body.get("timestamp", 0)
        if not isinstance(timestamp, (int, float)) or isinstance(timestamp, bool):
            timestamp = 0
        previous = self._clipboard_times.get(connection.device_id, 0)
        if timestamp and timestamp <= previous:
            return
        self._clipboard_times[connection.device_id] = int(timestamp)
        try:
            self.desktop.set_clipboard(content)
            self.emit("clipboard_received", deviceId=connection.device_id, content=content)
        except DesktopError as exc:
            self.emit("error", deviceId=connection.device_id, error=str(exc))

    def clipboard_changed(self, content: str, device_id: Optional[str] = None) -> None:
        if not self.settings.get("clipboard_enabled") or not isinstance(content, str):
            return
        timestamp = int(time.time() * 1000)
        body = {"content": content, "timestamp": timestamp, "source": self.identity.device_id}
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                try:
                    self._send_on(connection, "mintconnect.clipboard", body)
                except EOFError:
                    pass

    def _receive_notification(self, connection: Connection, body: Dict[str, Any]) -> None:
        if not self.settings.get("notifications_enabled"):
            return
        if body.get("isCancel"):
            self.emit("notification_cancel", deviceId=connection.device_id, body=body)
            return
        title = str(body.get("title", "Notification"))[:256]
        text = str(body.get("text", body.get("ticker", "")))[:4096]
        try:
            self.desktop.show_notification(title, text)
            self.emit("notification_received", deviceId=connection.device_id, body=body)
        except DesktopError as exc:
            self.emit("error", deviceId=connection.device_id, error=str(exc))

    def notification(self, title: str, text: str, device_id: Optional[str] = None) -> None:
        if not self.settings.get("notifications_enabled"):
            return
        body = {"id": uuid.uuid4().hex, "title": title[:256], "text": text[:4096],
                "ticker": f"{title}: {text}"[:4096], "appName": "Mint Connect",
                "isClearable": True, "silent": False, "time": str(int(time.time() * 1000))}
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                self._send_on(connection, "mintconnect.notification", body)

    def battery_changed(self, charge: int, charging: bool, device_id: Optional[str] = None) -> None:
        body = {"currentCharge": max(-1, min(100, int(charge))), "isCharging": bool(charging), "thresholdEvent": 0}
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                self._send_on(connection, "mintconnect.battery", body)

    def _receive_media_request(self, connection: Connection, body: Dict[str, Any]) -> None:
        action = body.get("action")
        if not isinstance(action, str) or action not in {"Play", "Pause", "PlayPause", "Next", "Previous", "Stop"}:
            return
        try:
            self.desktop.media_action(action, str(body.get("player", "")))
            self.emit("media_executed", deviceId=connection.device_id, action=action)
        except DesktopError as exc:
            self.emit("error", deviceId=connection.device_id, error=str(exc))

    def publish_media_state(self) -> None:
        try:
            states = self.desktop.media_state()
        except (DesktopError, OSError):
            return
        if not states:
            return
        for connection in list(self._connections.values()):
            if not self._is_paired(connection):
                continue
            body: Dict[str, Any] = {"players": states}
            body.update(states[0])
            try:
                self._send_on(connection, "mintconnect.media", body)
            except EOFError:
                return

    def media_action(self, action: str, device_id: Optional[str] = None) -> None:
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                self._send_on(connection, "mintconnect.media.request", {"action": action, "player": ""})

    def remote_action(self, body: Dict[str, Any], device_id: Optional[str] = None) -> None:
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                self._send_on(connection, "mintconnect.remote", body)

    def volume_changed(self, volume: int, muted: Optional[bool] = None, device_id: Optional[str] = None) -> None:
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                self._send_on(connection, "mintconnect.volume", {"volume": int(volume), "muted": muted})

    def find_phone(self, device_id: Optional[str] = None) -> None:
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                self._send_on(connection, "mintconnect.find_phone", {})

    def ping(self, device_id: Optional[str] = None) -> None:
        for connection in list(self._connections.values()):
            if device_id and connection.device_id != device_id:
                continue
            if self._is_paired(connection):
                self._send_on(connection, "mintconnect.ping", {"message": "ping", "reply": False})

    def _receive_command(self, connection: Connection, body: Dict[str, Any]) -> None:
        command_id = body.get("commandId")
        if not self.settings.get("commands_enabled") or not isinstance(command_id, str):
            self.emit("rejected", deviceId=connection.device_id, packetType="mintconnect.command",
                      reason="commandes désactivées")
            return
        try:
            result = self.desktop.run_command(command_id)
            result.update({"commandId": command_id})
            self._send_on(connection, "mintconnect.command.result", result)
        except DesktopError as exc:
            self._send_on(connection, "mintconnect.command.result",
                          {"commandId": command_id, "success": False, "error": str(exc)})

    def send_files(self, device_id: str, paths: List[str | Path]) -> List[Dict[str, Any]]:
        connection = self._connections.get(device_id)
        if not connection or not self._is_paired(connection):
            raise RuntimeError("appareil non associé ou non connecté")
        results = []
        paths = paths[:100]
        for index, value in enumerate(paths):
            path = Path(value).expanduser()
            if not path.is_file():
                raise FileNotFoundError(path)
            size = path.stat().st_size
            if size > 2 * 1024 * 1024 * 1024:
                raise ValueError("fichier trop volumineux")
            digest = hashlib.sha256()
            with path.open("rb") as handle:
                for chunk in iter(lambda: handle.read(65536), b""):
                    digest.update(chunk)
            transfer_id = uuid.uuid4().hex
            body = {"transferId": transfer_id, "filename": path.name, "size": size,
                    "sha256": digest.hexdigest(), "index": index, "count": len(paths)}
            packet = make_packet("mintconnect.file", body, self._next_id(), payload_size=size)
            self.emit("file_sending", deviceId=device_id, filename=path.name, size=size)
            connection.send_packet(packet, path, lambda sent, total: self.emit(
                "file_progress", deviceId=device_id, filename=path.name, sent=sent, total=total))
            results.append({"transferId": transfer_id, "filename": path.name, "size": size})
            self.emit("file_sent", deviceId=device_id, filename=path.name, size=size)
        return results

    def _receive_file(self, connection: Connection, packet: Dict[str, Any], stream: PacketStream) -> None:
        body = packet["body"]
        size = packet.get("payloadSize", 0)
        transfer_id = str(body.get("transferId", uuid.uuid4().hex))[:128]
        filename_for_result = str(body.get("filename", "fichier"))
        paired = self._is_paired(connection)
        if not paired:
            stream.discard_exact(size)
            self.emit("rejected", deviceId=connection.device_id, packetType="mintconnect.file",
                      reason="association requise")
            return
        if not self._plugin_allowed(connection, "file"):
            stream.discard_exact(size)
            self.emit("rejected", deviceId=connection.device_id, packetType="mintconnect.file",
                      reason="fichiers désactivés pour cet appareil")
            return
        if not self.settings.get("receive_files"):
            stream.discard_exact(size)
            self._send_on(connection, "mintconnect.file.result",
                          {"transferId": transfer_id, "success": False, "error": "réception désactivée"})
            return
        temporary: Optional[Path] = None
        copy_started = False
        try:
            filename = safe_filename(body.get("filename"))
            filename_for_result = filename
            expected_hash = body.get("sha256")
            if expected_hash is not None and (not isinstance(expected_hash, str) or len(expected_hash) != 64):
                raise ProtocolError("empreinte de fichier invalide")
            directory = self.settings.download_directory()
            directory.mkdir(parents=True, exist_ok=True)
            destination = self._available_destination(directory, filename)
            fd, temporary_name = tempfile.mkstemp(prefix=".mint-connect-", dir=directory)
            temporary = Path(temporary_name)
            digest = hashlib.sha256()
            received = 0
            with os.fdopen(fd, "wb") as handle:
                def write_chunk(chunk: bytes) -> None:
                    nonlocal received
                    handle.write(chunk)
                    digest.update(chunk)
                    received += len(chunk)
                    self.emit("file_progress", deviceId=connection.device_id, filename=filename,
                              sent=received, total=size)
                copy_started = True
                stream.copy_exact(size, write_chunk)
            if expected_hash and not hmac.compare_digest(digest.hexdigest(), expected_hash.lower()):
                raise ProtocolError("empreinte du fichier reçue incorrecte")
            # lien atomique sans écraser un fichier créé entre-temps
            os.link(temporary, destination)
            temporary.unlink()
            temporary = None
            self._send_on(connection, "mintconnect.file.result",
                          {"transferId": transfer_id, "success": True, "filename": filename})
            self.emit("file_received", deviceId=connection.device_id, filename=filename,
                      path=str(destination), size=size)
        except (ProtocolError, OSError, EOFError, ValueError) as exc:
            if temporary:
                try:
                    temporary.unlink()
                except OSError:
                    pass
            # Avant la copie, le payload est intact et peut être vidé pour
            # conserver la synchronisation. Pendant la copie, on ferme la session.
            if not copy_started and not isinstance(exc, EOFError):
                try:
                    stream.discard_exact(size)
                except EOFError:
                    raise
            try:
                self._send_on(connection, "mintconnect.file.result",
                              {"transferId": transfer_id, "success": False, "filename": filename_for_result,
                               "error": str(exc)})
            except EOFError:
                pass
            self.emit("file_error", deviceId=connection.device_id, filename=filename_for_result, error=str(exc))
            if copy_started or isinstance(exc, EOFError):
                raise

    @staticmethod
    def _available_destination(directory: Path, filename: str) -> Path:
        candidate = directory / filename
        if not candidate.exists():
            return candidate
        path = Path(filename)
        for number in range(1, 10000):
            candidate = directory / f"{path.stem} ({number}){path.suffix}"
            if not candidate.exists():
                return candidate
        raise ProtocolError("trop de fichiers du même nom")

    def _schedule_reconnect(self, device_id: str) -> None:
        if device_id in self._reconnect_timers or not self._running.is_set():
            return
        record = self.store.get(device_id)
        if not record or not record.paired or not record.address:
            return
        attempt = self._reconnect_attempts.get(device_id, 0)
        delay = min(300, 2 ** min(attempt, 8))
        self._reconnect_attempts[device_id] = attempt + 1

        def reconnect() -> None:
            self._reconnect_timers.pop(device_id, None)
            if not self._running.is_set() or device_id in self._connections:
                return
            current = self.store.get(device_id)
            if current and current.paired and current.address:
                self._connect_guarded(device_id, current.address, current.port)
                if device_id not in self._connections:
                    self._schedule_reconnect(device_id)

        timer = threading.Timer(delay, reconnect)
        timer.daemon = True
        self._reconnect_timers[device_id] = timer
        timer.start()
