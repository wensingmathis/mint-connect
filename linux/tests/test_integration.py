import hashlib
import threading
import time
from pathlib import Path

import pytest

from mint_connect.crypto import load_or_create_identity
from mint_connect.desktop import DesktopAdapter
from mint_connect.manager import ConnectManager
from mint_connect.protocol import make_packet
from mint_connect.store import DeviceStore, SettingsStore


class FakeDesktop(DesktopAdapter):
    def __init__(self):
        self.events = []
        self.commands = {}

    def set_clipboard(self, text):
        self.events.append(("clipboard", text))

    def show_notification(self, title, text):
        self.events.append(("notification", title, text))

    def media_action(self, action, player=""):
        self.events.append(("media", action, player))

    def remote_action(self, body):
        self.events.append(("remote", body))

    def set_volume(self, volume, muted=None):
        self.events.append(("volume", volume, muted))

    def run_command(self, command_id):
        self.events.append(("command", command_id))
        return {"success": True, "exitCode": 0}


class Node:
    def __init__(self, root: Path, name: str, device_type: str):
        self.identity = load_or_create_identity(root / name, name, device_type)
        self.store = DeviceStore(root / f"{name}-devices.json")
        self.settings = SettingsStore(root / f"{name}-settings.json")
        self.settings.set("download_directory", str(root / f"{name}-downloads"))
        self.desktop = FakeDesktop()
        self.manager = ConnectManager(self.identity, self.store, self.settings, self.desktop,
                                      host="127.0.0.1", tcp_port=0, udp_port=0,
                                      discovery=False, auto_reconnect=False)
        self.events = []
        self.manager.add_listener(lambda event, data: self.events.append((event, data)))
        self.manager.start()

    def wait_for(self, event: str, timeout: float = 5):
        deadline = time.time() + timeout
        while time.time() < deadline:
            for item in self.events:
                if item[0] == event:
                    return item[1]
            time.sleep(0.02)
        raise AssertionError(f"événement {event} absent; événements={self.events}")

    def close(self):
        self.manager.stop()


@pytest.fixture
def pair(tmp_path):
    a = Node(tmp_path, "ordinateur", "desktop")
    b = Node(tmp_path, "telephone", "phone")
    b.manager.connect_to(a.identity.device_id, "127.0.0.1", a.manager.tcp_port)
    a.wait_for("connected")
    b.wait_for("connected")
    yield a, b
    a.close()
    b.close()


def associate(a: Node, b: Node):
    a.manager.request_pair(b.identity.device_id)
    request = b.wait_for("pair_request")
    assert len(request["verificationCode"]) == 8
    b.manager.accept_pair(a.identity.device_id, request["timestamp"])
    # Validation visuelle côté demandeur, comme le bouton GTK/Android.
    a.manager.confirm_pair(b.identity.device_id)
    deadline = time.time() + 5
    while time.time() < deadline:
        if a.store.is_paired(b.identity.device_id) and b.store.is_paired(a.identity.device_id):
            return
        time.sleep(0.02)
    raise AssertionError("association non terminée")


def test_pair_response_waits_for_requester_confirmation(pair):
    a, b = pair
    a.manager.request_pair(b.identity.device_id)
    request = b.wait_for("pair_request")
    b.manager.accept_pair(a.identity.device_id, request["timestamp"])
    deadline = time.time() + 5
    while time.time() < deadline and b.identity.device_id not in a.manager._pending_responses:
        time.sleep(0.02)
    assert b.identity.device_id in a.manager._pending_responses
    assert not a.store.is_paired(b.identity.device_id)
    assert not b.store.is_paired(a.identity.device_id)
    a.manager.confirm_pair(b.identity.device_id)
    deadline = time.time() + 5
    while time.time() < deadline:
        if a.store.is_paired(b.identity.device_id) and b.store.is_paired(a.identity.device_id):
            return
        time.sleep(0.02)
    raise AssertionError("association non finalisée après confirmation")


def test_pairing_and_bidirectional_features(pair):
    a, b = pair
    # Aucun plugin functional n'est exécuté avant l'association.
    connection = b.manager._connections[a.identity.device_id]
    connection.send_packet(make_packet("mintconnect.ping", {"message": "intrus"}))
    a.wait_for("rejected")
    associate(a, b)
    a.manager.ping(b.identity.device_id)
    b.wait_for("ping")
    a.manager.clipboard_changed("texte du PC", b.identity.device_id)
    b.wait_for("clipboard_received")
    assert ("clipboard", "texte du PC") in b.desktop.events
    b.manager.clipboard_changed("texte du téléphone", a.identity.device_id)
    a.wait_for("clipboard_received")
    assert ("clipboard", "texte du téléphone") in a.desktop.events
    a.manager.notification("Titre", "Corps", b.identity.device_id)
    b.wait_for("notification_received")
    assert ("notification", "Titre", "Corps") in b.desktop.events
    a.manager.battery_changed(82, True, b.identity.device_id)
    b.wait_for("battery")
    a.manager.media_action("Next", b.identity.device_id)
    b.wait_for("media_executed")
    assert ("media", "Next", "") in b.desktop.events
    b.settings.set("remote_input_enabled", True)
    a.manager.remote_action({"dx": 4, "dy": -2}, b.identity.device_id)
    b.wait_for("remote_executed")
    assert ("remote", {"dx": 4, "dy": -2}) in b.desktop.events
    a.manager.volume_changed(35, False, b.identity.device_id)
    b.wait_for("volume_changed")
    assert ("volume", 35, False) in b.desktop.events
    a.manager.find_phone(b.identity.device_id)
    b.wait_for("find_phone")


def test_multiple_files_and_return_transfer(pair, tmp_path):
    a, b = pair
    associate(a, b)
    first = tmp_path / "un.txt"
    second = tmp_path / "deux.bin"
    first.write_text("bonjour", encoding="utf-8")
    second.write_bytes(bytes(range(256)) * 20)
    a.manager.send_files(b.identity.device_id, [first, second])
    deadline = time.time() + 5
    received = []
    while time.time() < deadline and len(received) < 2:
        received = [event for event in b.events if event[0] == "file_received"]
        time.sleep(0.02)
    assert len(received) == 2
    assert (tmp_path / "telephone-downloads" / "un.txt").read_text(encoding="utf-8") == "bonjour"
    assert (tmp_path / "telephone-downloads" / "deux.bin").read_bytes() == second.read_bytes()
    # Renvoi dans l'autre sens.
    b.manager.send_files(a.identity.device_id, [second])
    deadline = time.time() + 5
    while time.time() < deadline and not any(e[0] == "file_received" for e in a.events):
        time.sleep(0.02)
    assert (tmp_path / "ordinateur-downloads" / "deux.bin").read_bytes() == second.read_bytes()


def test_invalid_filename_does_not_desynchronize_stream(pair):
    a, b = pair
    associate(a, b)
    connection = a.manager._connections[b.identity.device_id]
    payload = b"secret"
    packet = make_packet("mintconnect.file", {"filename": "../danger", "transferId": "bad"},
                         payload_size=len(payload))
    connection.send_packet(packet)
    # Envoyer le payload manuellement après l'en-tête est nécessaire pour ce test
    # bas niveau ; Connection.send_packet sans chemin ne l'ajoute pas.
    connection.channel.sendall(payload)
    b.wait_for("file_error")
    assert not (tmp_path := b.settings.download_directory() / "danger").exists()
    a.manager.ping(b.identity.device_id)
    b.wait_for("ping")


def test_commands_require_explicit_opt_in(pair):
    a, b = pair
    associate(a, b)
    connection = b.manager._connections[a.identity.device_id]
    connection.send_packet(make_packet("mintconnect.command", {"commandId": "test"}))
    a.wait_for("rejected")
    a.manager.settings.set("commands_enabled", True)
    a.desktop.commands = {"test": "echo test"}
    connection.send_packet(make_packet("mintconnect.command", {"commandId": "test"}))
    result = b.wait_for("command_result")
    assert result["body"]["success"] is True
    assert ("command", "test") in a.desktop.events


def test_reconnect_after_channel_loss(tmp_path):
    a = Node(tmp_path, "a", "desktop")
    b = Node(tmp_path, "b", "phone")
    a.manager.auto_reconnect = True
    b.manager.auto_reconnect = True
    try:
        b.manager.connect_to(a.identity.device_id, "127.0.0.1", a.manager.tcp_port)
        a.wait_for("connected")
        b.wait_for("connected")
        associate(a, b)
        # Fermer le côté B force les deux boucles à détecter la coupure.
        b.manager._connections[a.identity.device_id].channel.close()
        deadline = time.time() + 8
        while time.time() < deadline:
            if len([e for e in a.events if e[0] == "connected"]) >= 2:
                return
            time.sleep(0.05)
        raise AssertionError(f"reconnexion absente: {a.events}")
    finally:
        a.close()
        b.close()
