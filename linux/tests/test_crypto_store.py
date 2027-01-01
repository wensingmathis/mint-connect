import json
import os

from mint_connect.crypto import load_or_create_identity, verification_code
from mint_connect.store import DeviceRecord, DeviceStore, SettingsStore


def test_identity_is_stable_and_private(tmp_path):
    first = load_or_create_identity(tmp_path / "identity", "Mon PC")
    second = load_or_create_identity(tmp_path / "identity", "Nom ignoré")
    assert first.device_id == second.device_id
    assert first.fingerprint == second.fingerprint
    assert os.stat(first.key_path).st_mode & 0o777 == 0o600
    assert len(first.device_id) == 32
    assert len(verification_code(first, second.certificate_der, 123)) == 8


def test_store_preserves_pairing_during_discovery(tmp_path):
    store = DeviceStore(tmp_path / "devices.json")
    identity = load_or_create_identity(tmp_path / "identity")
    store.mark_paired(identity.device_id, "Téléphone", "phone", "a" * 64)
    store.set_disabled_plugins(identity.device_id, ["file"])
    store.upsert(DeviceRecord(identity.device_id, "Nouveau nom", "phone", "", False))
    record = store.get(identity.device_id)
    assert record.paired is True
    assert record.fingerprint == "a" * 64
    assert record.disabled_plugins == ["file"]
    assert os.stat(store.path).st_mode & 0o777 == 0o600


def test_settings_roundtrip(tmp_path):
    settings = SettingsStore(tmp_path / "settings.json")
    settings.set("clipboard_enabled", False)
    settings.set("download_directory", str(tmp_path / "downloads"))
    loaded = SettingsStore(tmp_path / "settings.json")
    assert loaded.get("clipboard_enabled") is False
    assert loaded.download_directory() == tmp_path / "downloads"
