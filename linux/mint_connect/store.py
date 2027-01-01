"""Registre local des appareils et préférences, sans service distant."""
from __future__ import annotations

import json
import os
import tempfile
import threading
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any, Dict, List, Optional

from .protocol import sanitize_device_name, valid_device_id


DEFAULT_SETTINGS: Dict[str, Any] = {
    "autostart": False,
    "start_minimized": True,
    "clipboard_enabled": True,
    "notifications_enabled": True,
    "remote_input_enabled": False,
    "commands_enabled": False,
    "receive_files": True,
    "download_directory": "~/MintConnect",
    "udp_port": 1716,
    "tcp_port": 1716,
}


@dataclass
class DeviceRecord:
    device_id: str
    name: str = "Appareil"
    device_type: str = "phone"
    fingerprint: str = ""
    paired: bool = False
    capabilities: List[str] = field(default_factory=list)
    address: str = ""
    port: int = 1716
    last_seen: float = 0.0
    disabled_plugins: List[str] = field(default_factory=list)

    def to_dict(self) -> Dict[str, Any]:
        return asdict(self)

    @classmethod
    def from_dict(cls, value: Dict[str, Any]) -> "DeviceRecord":
        device_id = value.get("deviceId", value.get("device_id", ""))
        if not valid_device_id(device_id):
            raise ValueError("identifiant d'appareil invalide dans le registre")
        return cls(
            device_id=device_id,
            name=sanitize_device_name(value.get("name"), "Appareil"),
            device_type=str(value.get("deviceType", value.get("device_type", "phone"))),
            fingerprint=str(value.get("fingerprint", "")),
            paired=bool(value.get("paired", False)),
            capabilities=[str(x) for x in value.get("capabilities", []) if isinstance(x, str)],
            address=str(value.get("address", "")),
            port=int(value.get("port", 1716)),
            last_seen=float(value.get("last_seen", 0)),
            disabled_plugins=[str(x) for x in value.get("disabled_plugins", value.get("disabledPlugins", []))
                              if isinstance(x, str)],
        )


class DeviceStore:
    def __init__(self, path: str | Path):
        self.path = Path(path).expanduser()
        self.path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        self._lock = threading.RLock()
        self._devices: Dict[str, DeviceRecord] = {}
        self._load()

    def _load(self) -> None:
        if not self.path.exists():
            return
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
            values = raw.get("devices", raw) if isinstance(raw, dict) else {}
            for key, value in values.items():
                if isinstance(value, dict):
                    record = DeviceRecord.from_dict(value)
                    self._devices[record.device_id] = record
        except (OSError, ValueError, TypeError) as exc:
            raise RuntimeError(f"registre illisible: {self.path}") from exc

    def _save_locked(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        payload = json.dumps({"devices": {k: v.to_dict() for k, v in self._devices.items()}},
                             ensure_ascii=False, indent=2).encode("utf-8")
        fd, temporary = tempfile.mkstemp(prefix=".devices-", dir=self.path.parent)
        try:
            with os.fdopen(fd, "wb") as handle:
                handle.write(payload)
                handle.flush()
                os.fsync(handle.fileno())
            os.chmod(temporary, 0o600)
            os.replace(temporary, self.path)
        finally:
            if os.path.exists(temporary):
                os.unlink(temporary)

    def get(self, device_id: str) -> Optional[DeviceRecord]:
        with self._lock:
            return self._devices.get(device_id)

    def all(self) -> List[DeviceRecord]:
        with self._lock:
            return sorted(self._devices.values(), key=lambda item: (not item.paired, item.name.lower()))

    def upsert(self, record: DeviceRecord, save: bool = True) -> DeviceRecord:
        with self._lock:
            previous = self._devices.get(record.device_id)
            if previous:
                # Une découverte ne peut jamais effacer l'association, le pinning
                # ou les autorisations choisies par l'utilisateur.
                record.disabled_plugins = list(previous.disabled_plugins)
            if previous and previous.paired:
                record.paired = True
                record.fingerprint = previous.fingerprint
            self._devices[record.device_id] = record
            if save:
                self._save_locked()
            return record

    def mark_paired(self, device_id: str, name: str, device_type: str, fingerprint: str,
                    capabilities: Optional[List[str]] = None, address: str = "", port: int = 1716) -> DeviceRecord:
        with self._lock:
            old = self._devices.get(device_id)
            record = DeviceRecord(device_id, sanitize_device_name(name), device_type, fingerprint, True,
                                  capabilities or (old.capabilities if old else []), address or (old.address if old else ""),
                                  port or (old.port if old else 1716), old.last_seen if old else 0)
            record.disabled_plugins = list(old.disabled_plugins) if old else []
            self._devices[device_id] = record
            self._save_locked()
            return record

    def set_disabled_plugins(self, device_id: str, plugins: List[str]) -> None:
        allowed = {"clipboard", "notification", "file", "media", "remote", "volume", "command", "battery", "ping"}
        if not isinstance(plugins, list) or any(plugin not in allowed for plugin in plugins):
            raise ValueError("plugin d'autorisation invalide")
        with self._lock:
            record = self._devices.get(device_id)
            if not record:
                raise KeyError(device_id)
            record.disabled_plugins = sorted(set(plugins))
            self._save_locked()

    def set_unpaired(self, device_id: str) -> None:
        with self._lock:
            record = self._devices.get(device_id)
            if record:
                record.paired = False
                record.fingerprint = ""
                self._save_locked()

    def remove(self, device_id: str) -> None:
        with self._lock:
            self._devices.pop(device_id, None)
            self._save_locked()

    def is_paired(self, device_id: str) -> bool:
        record = self.get(device_id)
        return bool(record and record.paired and record.fingerprint)


class SettingsStore:
    def __init__(self, path: str | Path):
        self.path = Path(path).expanduser()
        self.path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        self._lock = threading.RLock()
        self.values = dict(DEFAULT_SETTINGS)
        if self.path.exists():
            try:
                loaded = json.loads(self.path.read_text(encoding="utf-8"))
                for key in self.values:
                    if key in loaded:
                        self.values[key] = loaded[key]
            except (OSError, ValueError) as exc:
                raise RuntimeError(f"préférences illisibles: {self.path}") from exc

    def get(self, key: str) -> Any:
        with self._lock:
            return self.values.get(key)

    def set(self, key: str, value: Any) -> None:
        if key not in DEFAULT_SETTINGS:
            raise KeyError(key)
        with self._lock:
            self.values[key] = value
            payload = json.dumps(self.values, ensure_ascii=False, indent=2).encode("utf-8")
            fd, temporary = tempfile.mkstemp(prefix=".settings-", dir=self.path.parent)
            with os.fdopen(fd, "wb") as handle:
                handle.write(payload)
                handle.flush()
                os.fsync(handle.fileno())
            os.chmod(temporary, 0o600)
            os.replace(temporary, self.path)

    def download_directory(self) -> Path:
        return Path(str(self.get("download_directory"))).expanduser()
