import socket
import threading

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

from mint_connect.crypto import _make_certificate, load_or_create_identity
from mint_connect.manager import Connection
from mint_connect.protocol import PacketStream, make_packet
from mint_connect.store import DeviceStore
from mint_connect.transport import TlsChannel, TransportError


def test_changed_certificate_is_rejected_after_pairing(tmp_path):
    a = load_or_create_identity(tmp_path / "a", "A")
    b = load_or_create_identity(tmp_path / "b", "B")
    old_fingerprint = b.fingerprint
    store_a = DeviceStore(tmp_path / "a.json")
    store_b = DeviceStore(tmp_path / "b.json")
    store_a.mark_paired(b.device_id, "B", "phone", old_fingerprint)

    # Nouvelle clé et nouveau certificat, mais même identifiant de pair.
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    certificate = _make_certificate(b.device_id, key)
    b.private_key = key
    b.certificate = certificate
    b.key_path.write_bytes(key.private_bytes(serialization.Encoding.PEM,
                                              serialization.PrivateFormat.PKCS8,
                                              serialization.NoEncryption()))
    b.cert_path.write_bytes(certificate.public_bytes(serialization.Encoding.PEM))
    assert b.fingerprint != old_fingerprint

    left, right = socket.socketpair()
    errors = []

    def server():
        try:
            TlsChannel(right, a, store_a, b.device_id, server_side=True).handshake()
        except TransportError as exc:
            errors.append(str(exc))

    thread = threading.Thread(target=server)
    thread.start()
    try:
        # Le client n'a pas de pinning : il accepte TOFU le certificat de A.
        TlsChannel(left, b, store_b, a.device_id, server_side=False).handshake()
    except TransportError:
        pass
    finally:
        left.close()
        right.close()
        thread.join(timeout=5)
    assert errors, "le certificat renouvelé a été accepté malgré le pinning"
    assert not thread.is_alive()


def test_tofu_allows_first_mutual_handshake(tmp_path):
    a = load_or_create_identity(tmp_path / "a", "A")
    b = load_or_create_identity(tmp_path / "b", "B")
    store_a = DeviceStore(tmp_path / "a.json")
    store_b = DeviceStore(tmp_path / "b.json")
    left, right = socket.socketpair()
    result = {}

    def server():
        result["server"] = TlsChannel(right, a, store_a, b.device_id, True).handshake().peer_fingerprint

    thread = threading.Thread(target=server)
    thread.start()
    client = TlsChannel(left, b, store_b, a.device_id, False).handshake()
    thread.join(timeout=5)
    assert result["server"] == b.fingerprint
    assert client.peer_fingerprint == a.fingerprint
    client.close()


def test_incomplete_outgoing_payload_closes_channel(tmp_path):
    class FakeChannel:
        def __init__(self):
            self.closed = False
            self.data = bytearray()

        def sendall(self, data):
            self.data.extend(data)

        def close(self):
            self.closed = True

    channel = FakeChannel()
    connection = Connection(channel, PacketStream(lambda _size: b""), "127.0.0.1", 1716, False)
    source = tmp_path / "short.txt"
    source.write_bytes(b"abc")
    packet = make_packet("mintconnect.file", {"filename": "short.txt"}, payload_size=10)
    with pytest.raises(EOFError):
        connection.send_packet(packet, source)
    assert channel.closed
