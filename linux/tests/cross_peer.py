#!/usr/bin/env python3
"""Pair Python utilisé par le test croisé Java/Kotlin (non collecté par pytest)."""
import argparse
import hashlib
import json
import time
from pathlib import Path

from mint_connect.crypto import load_or_create_identity
from mint_connect.protocol import PacketStream, encode_packet, make_packet
from mint_connect.store import DeviceStore
from mint_connect.transport import TlsChannel


def identity_body(identity, port=1716):
    return {
        "deviceId": identity.device_id,
        "protocolVersion": 1,
        "deviceName": identity.name,
        "deviceType": identity.device_type,
        "tcpPort": port,
        "incomingCapabilities": [],
        "outgoingCapabilities": [],
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--peer-id", required=True)
    parser.add_argument("--config", required=True)
    args = parser.parse_args()
    root = Path(args.config)
    identity = load_or_create_identity(root / "identity", "Python Phone", "phone")
    store = DeviceStore(root / "devices.json")
    import socket
    raw = socket.create_connection(("127.0.0.1", args.port), timeout=10)
    channel = TlsChannel(raw, identity, store, args.peer_id, server_side=False).handshake()
    stream = PacketStream(channel.recv)
    try:
        channel.sendall(encode_packet(make_packet("mintconnect.identity", identity_body(identity), 1)))
        remote = stream.read_packet()
        assert remote["type"] == "mintconnect.identity"
        assert remote["body"]["deviceId"] == args.peer_id
        timestamp = int(time.time())
        channel.sendall(encode_packet(make_packet("mintconnect.pair", {"pair": True, "timestamp": timestamp}, 2)))
        response = stream.read_packet()
        assert response["type"] == "mintconnect.pair"
        assert response["body"]["pair"] is True
        assert response["body"]["response"] is True
        assert response["body"]["timestamp"] == timestamp
        channel.sendall(encode_packet(make_packet("mintconnect.pair", {
            "pair": True, "timestamp": timestamp, "response": True, "confirmed": True,
        }, 3)))
        store.mark_paired(args.peer_id, "Java PC", "desktop", channel.peer_fingerprint)
        channel.sendall(encode_packet(make_packet("mintconnect.ping", {"message": "cross", "reply": False}, 4)))
        reply = stream.read_packet()
        assert reply["type"] == "mintconnect.ping" and reply["body"]["reply"] is True
        channel.sendall(encode_packet(make_packet("mintconnect.clipboard", {
            "content": "croisé Linux ↔ Kotlin", "timestamp": int(time.time() * 1000),
        }, 4)))
        file_packet = stream.read_packet()
        assert file_packet["type"] == "mintconnect.file"
        file_body = file_packet["body"]
        payload = stream.read_exact(file_packet["payloadSize"])
        assert payload == "fichier croisé Linux ↔ Kotlin".encode("utf-8")
        assert hashlib.sha256(payload).hexdigest() == file_body["sha256"]
        channel.sendall(encode_packet(make_packet("mintconnect.file.result", {
            "transferId": file_body["transferId"], "success": True, "filename": file_body["filename"],
        }, 5)))
        done = stream.read_packet()
        assert done["type"] == "mintconnect.ping" and done["body"]["message"] == "done"
        print("CROSS_PEER_OK", flush=True)
    finally:
        channel.close()


if __name__ == "__main__":
    main()
