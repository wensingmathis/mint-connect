"""Découverte UDP locale du profil Mint Connect."""
from __future__ import annotations

import socket
import threading
import time
from dataclasses import dataclass
from typing import Callable, Optional

from .crypto import Identity
from .protocol import decode_packet, make_packet, sanitize_device_name, valid_device_id


@dataclass
class DiscoveredDevice:
    device_id: str
    name: str
    device_type: str
    address: str
    port: int
    protocol_version: int


class DiscoveryService:
    def __init__(self, identity: Identity, port: int = 1716, tcp_port: int = 1716,
                 on_device: Optional[Callable[[DiscoveredDevice], None]] = None,
                 bind_address: str = "0.0.0.0", broadcast_address: str = "255.255.255.255",
                 interval: float = 5.0):
        self.identity = identity
        self.port = port
        self.tcp_port = tcp_port
        self.on_device = on_device
        self.bind_address = bind_address
        self.broadcast_address = broadcast_address
        self.interval = interval
        self._socket: Optional[socket.socket] = None
        self._thread: Optional[threading.Thread] = None
        self._stop = threading.Event()

    def announcement(self) -> bytes:
        body = {
            "deviceId": self.identity.device_id,
            "protocolVersion": 1,
            "tcpPort": self.tcp_port,
            "deviceName": self.identity.name,
            "deviceType": self.identity.device_type,
        }
        import json
        return json.dumps(make_packet("mintconnect.identity", body), ensure_ascii=False,
                          separators=(",", ":")).encode("utf-8") + b"\n"

    def start(self) -> None:
        if self._thread and self._thread.is_alive():
            return
        self._stop.clear()
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        if hasattr(socket, "SO_REUSEPORT"):
            try:
                sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
            except OSError:
                pass
        sock.bind((self.bind_address, self.port))
        sock.settimeout(1.0)
        self._socket = sock
        self.port = sock.getsockname()[1]
        self._thread = threading.Thread(target=self._run, name="mint-connect-discovery", daemon=True)
        self._thread.start()

    def _run(self) -> None:
        assert self._socket is not None
        next_announcement = 0.0
        while not self._stop.is_set():
            now = time.monotonic()
            if now >= next_announcement:
                self.announce_once()
                next_announcement = now + self.interval
            try:
                data, address = self._socket.recvfrom(65535)
            except socket.timeout:
                continue
            except OSError:
                break
            try:
                packet = decode_packet(data.strip())
                if packet["type"] != "mintconnect.identity":
                    continue
                body = packet["body"]
                device_id = body.get("deviceId")
                port = body.get("tcpPort")
                version = body.get("protocolVersion")
                if device_id == self.identity.device_id or not valid_device_id(device_id):
                    continue
                if not isinstance(port, int) or not 1 <= port <= 65535 or version != 1:
                    continue
                device = DiscoveredDevice(device_id, sanitize_device_name(body.get("deviceName")),
                                          str(body.get("deviceType", "phone")), address[0], port, version)
                if self.on_device:
                    self.on_device(device)
            except (ValueError, TypeError, OSError):
                continue

    def announce_once(self) -> None:
        if not self._socket:
            return
        try:
            self._socket.sendto(self.announcement(), (self.broadcast_address, self.port))
        except OSError:
            # certain réseaux ne permettent pas le broadcast ; l'écoute reste active
            pass

    def stop(self) -> None:
        self._stop.set()
        if self._socket:
            try:
                self._socket.close()
            except OSError:
                pass
            self._socket = None
        if self._thread:
            self._thread.join(timeout=2)
            self._thread = None
