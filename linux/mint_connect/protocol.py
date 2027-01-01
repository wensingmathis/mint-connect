"""Codec et validation du profil Mint Connect 1.

Les en-têtes JSON sont terminés par un saut de ligne. Un payload binaire, s'il est
présente, suit immédiatement l'en-tête sur le même flux TLS.
"""
from __future__ import annotations

import json
import re
import uuid
from typing import Any, Callable, Dict, Optional

PROTOCOL_VERSION = 1
MAX_HEADER_BYTES = 1024 * 1024
MAX_PAYLOAD_BYTES = 2 * 1024 * 1024 * 1024
_DEVICE_ID = re.compile(r"^[a-zA-Z0-9_-]{32,38}$")
_PACKET_TYPE = re.compile(r"^mintconnect(?:\.[a-z_]+)+$")
_FORBIDDEN_NAME = re.compile(r"[\"',;:.!?()\[\]<>]")


class ProtocolError(ValueError):
    """Paquet invalide ou non autorisé."""


def new_device_id() -> str:
    return uuid.uuid4().hex


def valid_device_id(value: Any) -> bool:
    return isinstance(value, str) and bool(_DEVICE_ID.fullmatch(value))


def sanitize_device_name(value: Any, fallback: str = "Appareil") -> str:
    if not isinstance(value, str):
        return fallback
    value = _FORBIDDEN_NAME.sub("", value)
    value = "".join(c for c in value if c.isprintable() and c not in "\r\n\t")
    value = " ".join(value.split())[:32].strip()
    return value or fallback


def safe_filename(value: Any) -> str:
    """Retourne un basename sûr, sans jamais laisser le serveur choisir un chemin."""
    if not isinstance(value, str) or not value or len(value) > 255:
        raise ProtocolError("nom de fichier invalide")
    if "\x00" in value or "/" in value or "\\" in value or ".." in value:
        raise ProtocolError("chemin de fichier refusé")
    if any(ord(c) < 32 for c in value):
        raise ProtocolError("caractère de contrôle dans le nom de fichier")
    value = value.strip()
    if value in {"", ".", ".."}:
        raise ProtocolError("nom de fichier vide")
    return value


def validate_packet(packet: Any) -> Dict[str, Any]:
    if not isinstance(packet, dict):
        raise ProtocolError("le paquet doit être un objet JSON")
    if not isinstance(packet.get("id"), int) or isinstance(packet.get("id"), bool) or packet["id"] < 0:
        raise ProtocolError("identifiant de paquet invalide")
    packet_type = packet.get("type")
    if not isinstance(packet_type, str) or not _PACKET_TYPE.fullmatch(packet_type):
        raise ProtocolError("type de paquet invalide")
    if not isinstance(packet.get("body"), dict):
        raise ProtocolError("body doit être un objet")
    if "payloadSize" in packet:
        size = packet["payloadSize"]
        if not isinstance(size, int) or isinstance(size, bool) or not 0 <= size <= MAX_PAYLOAD_BYTES:
            raise ProtocolError("taille de payload invalide")
        info = packet.get("payloadTransferInfo")
        if not isinstance(info, dict) or info.get("channel") != "main":
            raise ProtocolError("canal de payload invalide")
    return packet


def make_packet(packet_type: str, body: Optional[Dict[str, Any]] = None, packet_id: int = 0,
                payload_size: Optional[int] = None) -> Dict[str, Any]:
    packet: Dict[str, Any] = {"id": packet_id, "type": packet_type, "body": body or {}}
    if payload_size is not None:
        packet["payloadSize"] = payload_size
        packet["payloadTransferInfo"] = {"channel": "main"}
    return validate_packet(packet)


def encode_packet(packet: Dict[str, Any]) -> bytes:
    validate_packet(packet)
    try:
        raw = json.dumps(packet, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8") + b"\n"
    except (TypeError, ValueError) as exc:
        raise ProtocolError(f"JSON invalide: {exc}") from exc
    if len(raw) > MAX_HEADER_BYTES:
        raise ProtocolError("en-tête de paquet trop volumineux")
    return raw


def decode_packet(raw: bytes | str) -> Dict[str, Any]:
    if isinstance(raw, bytes):
        try:
            raw = raw.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ProtocolError("paquet non UTF-8") from exc
    try:
        packet = json.loads(raw)
    except (TypeError, json.JSONDecodeError) as exc:
        raise ProtocolError(f"JSON invalide: {exc}") from exc
    return validate_packet(packet)


class PacketStream:
    """Lecture incrémentale d'en-têtes et de payloads sur un flux bloquant.

    ``read_packet`` ne consomme pas le payload : l'appelant doit ensuite utiliser
    ``read_exact`` ou ``discard_exact`` avant de lire le paquet suivant.
    """

    def __init__(self, read_func: Callable[[int], bytes]):
        self._read_func = read_func
        self._buffer = bytearray()

    def _fill(self) -> bool:
        chunk = self._read_func(65536)
        if not chunk:
            return False
        if not isinstance(chunk, (bytes, bytearray)):
            raise ProtocolError("flux non binaire")
        self._buffer.extend(chunk)
        return True

    def read_packet(self) -> Dict[str, Any]:
        while True:
            index = self._buffer.find(b"\n")
            if index >= 0:
                if index > MAX_HEADER_BYTES:
                    raise ProtocolError("en-tête de paquet trop volumineux")
                raw = bytes(self._buffer[:index])
                del self._buffer[: index + 1]
                return decode_packet(raw)
            if len(self._buffer) > MAX_HEADER_BYTES:
                raise ProtocolError("en-tête de paquet trop volumineux")
            if not self._fill():
                raise EOFError("flux fermé")

    def read_exact(self, size: int, chunk_size: int = 65536) -> bytes:
        if size < 0 or size > MAX_PAYLOAD_BYTES:
            raise ProtocolError("taille de lecture invalide")
        result = bytearray()
        while len(result) < size:
            if self._buffer:
                take = min(size - len(result), len(self._buffer), chunk_size)
                result.extend(self._buffer[:take])
                del self._buffer[:take]
                continue
            if not self._fill():
                raise EOFError("payload incomplet")
        return bytes(result)

    def copy_exact(self, size: int, write_func: Callable[[bytes], Any],
                   progress_func: Optional[Callable[[int], None]] = None) -> None:
        remaining = size
        if remaining < 0 or remaining > MAX_PAYLOAD_BYTES:
            raise ProtocolError("taille de payload invalide")
        while remaining:
            if self._buffer:
                take = min(remaining, len(self._buffer), 65536)
                chunk = bytes(self._buffer[:take])
                del self._buffer[:take]
            else:
                chunk = self._read_func(min(65536, remaining))
                if not chunk:
                    raise EOFError("payload incomplet")
                if len(chunk) > remaining:
                    # Un lecteur de test ou un adaptateur peut renvoyer plus que
                    # demandé : conserver le surplus pour le paquet suivant.
                    self._buffer.extend(chunk[remaining:])
                    chunk = chunk[:remaining]
            write_func(chunk)
            remaining -= len(chunk)
            if progress_func:
                progress_func(size - remaining)

    def discard_exact(self, size: int) -> None:
        self.copy_exact(size, lambda _chunk: None)
