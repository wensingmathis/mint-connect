import json
import socket
import time

from mint_connect.crypto import load_or_create_identity
from mint_connect.discovery import DiscoveryService
from mint_connect.protocol import make_packet


def _free_udp_port():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind(("127.0.0.1", 0))
    port = sock.getsockname()[1]
    sock.close()
    return port


def test_udp_discovery_and_validation(tmp_path):
    identity = load_or_create_identity(tmp_path / "identity")
    port = _free_udp_port()
    found = []
    service = DiscoveryService(identity, port=port, tcp_port=1716,
                               on_device=found.append, bind_address="127.0.0.1",
                               broadcast_address="127.0.0.1", interval=60)
    service.start()
    try:
        other = load_or_create_identity(tmp_path / "other", "Téléphone", "phone")
        body = {"deviceId": other.device_id, "protocolVersion": 1, "tcpPort": 1716,
                "deviceName": other.name, "deviceType": "phone"}
        sender = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        packet = json.dumps(make_packet("mintconnect.identity", body)).encode() + b"\n"
        sender.sendto(packet, ("127.0.0.1", port))
        sender.close()
        deadline = time.time() + 3
        while not found and time.time() < deadline:
            time.sleep(0.02)
        assert len(found) == 1
        assert found[0].device_id == other.device_id
        assert found[0].address == "127.0.0.1"
        # Une annonce de son propre identifiant est ignorée.
        sender = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        own = dict(body, deviceId=identity.device_id)
        sender.sendto(json.dumps(make_packet("mintconnect.identity", own)).encode() + b"\n",
                      ("127.0.0.1", port))
        sender.close()
        time.sleep(0.15)
        assert len(found) == 1
    finally:
        service.stop()
