import json

import pytest

from mint_connect.protocol import (PacketStream, ProtocolError, decode_packet, encode_packet,
                                   make_packet, safe_filename, sanitize_device_name)


def test_packet_roundtrip_unicode():
    packet = make_packet("mintconnect.clipboard", {"content": "Bonjour ☕", "timestamp": 42}, 7)
    assert decode_packet(encode_packet(packet)) == packet


def test_packet_rejects_invalid_type_and_size():
    with pytest.raises(ProtocolError):
        make_packet("kdeconnect.ping", {})
    with pytest.raises(ProtocolError):
        make_packet("mintconnect.file", {}, payload_size=-1)
    with pytest.raises(ProtocolError):
        decode_packet(b"not json\n")


def test_stream_preserves_payload_and_next_header():
    first = make_packet("mintconnect.file", {"filename": "a.txt"}, payload_size=5)
    second = make_packet("mintconnect.ping", {"message": "after"})
    wire = encode_packet(first) + b"hello" + encode_packet(second)
    chunks = [wire[:3], wire[3:17], wire[17:23], wire[23:]]
    stream = PacketStream(lambda _n: chunks.pop(0) if chunks else b"")
    assert stream.read_packet() == first
    assert stream.read_exact(5) == b"hello"
    assert stream.read_packet() == second


def test_stream_handles_reader_returning_too_much():
    first = make_packet("mintconnect.file", {}, payload_size=3)
    second = make_packet("mintconnect.ping", {})
    wire = encode_packet(first) + b"abc" + encode_packet(second)
    # Le lecteur ignore la taille demandée pour vérifier la protection du buffer.
    stream = PacketStream(lambda _n: wire)
    assert stream.read_packet()["payloadSize"] == 3
    output = bytearray()
    stream.copy_exact(3, output.extend)
    assert output == b"abc"
    assert stream.read_packet() == second


def test_filename_and_name_sanitization():
    assert safe_filename("photo.jpg") == "photo.jpg"
    for value in ("../secret", "a/b", "a\\b", "a..b", "bad\x00name"):
        with pytest.raises(ProtocolError):
            safe_filename(value)
    assert sanitize_device_name('bad"name:;') == "badname"
    assert len(sanitize_device_name("x" * 100)) <= 32
