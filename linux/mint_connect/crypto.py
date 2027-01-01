"""Identités X.509 et vérification d'association Mint Connect."""
from __future__ import annotations

import hashlib
import hmac
import json
import os
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Dict, Optional

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID

from .protocol import new_device_id, sanitize_device_name, valid_device_id


class IdentityError(RuntimeError):
    pass


@dataclass
class Identity:
    device_id: str
    name: str
    device_type: str
    private_key: rsa.RSAPrivateKey
    certificate: x509.Certificate
    key_path: Path
    cert_path: Path

    @property
    def public_key_bytes(self) -> bytes:
        return self.certificate.public_key().public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )

    @property
    def certificate_der(self) -> bytes:
        return self.certificate.public_bytes(serialization.Encoding.DER)

    @property
    def fingerprint(self) -> str:
        return certificate_fingerprint(self.certificate_der)


def certificate_fingerprint(certificate_der: bytes) -> str:
    return hashlib.sha256(certificate_der).hexdigest()


def verification_code(local: Identity, remote_certificate_der: bytes, timestamp: int) -> str:
    """Code court affiché pour comparer manuellement les deux identités."""
    try:
        remote = x509.load_der_x509_certificate(remote_certificate_der)
        remote_public = remote.public_key().public_bytes(
            serialization.Encoding.DER,
            serialization.PublicFormat.SubjectPublicKeyInfo,
        )
    except Exception as exc:
        raise IdentityError("certificat distant illisible") from exc
    material = b"".join(sorted((local.public_key_bytes, remote_public))) + str(timestamp).encode("ascii")
    return hashlib.sha256(material).hexdigest()[:8]


def _write_private(path: Path, data: bytes) -> None:
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL
    fd = os.open(path, flags, 0o600)
    with os.fdopen(fd, "wb") as handle:
        handle.write(data)
    os.chmod(path, 0o600)


def _make_certificate(device_id: str, key: rsa.RSAPrivateKey) -> x509.Certificate:
    now = datetime.now(timezone.utc)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, device_id)])
    return (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(days=1))
        .not_valid_after(now + timedelta(days=3650))
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .sign(key, hashes.SHA256())
    )


def load_or_create_identity(directory: str | Path, name: str = "Linux Mint", device_type: str = "desktop") -> Identity:
    directory = Path(directory).expanduser()
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    os.chmod(directory, 0o700)
    key_path = directory / "identity.key"
    cert_path = directory / "identity.crt"
    metadata_path = directory / "identity.json"

    if key_path.exists() and cert_path.exists():
        key = serialization.load_pem_private_key(key_path.read_bytes(), password=None)
        cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
        if not isinstance(key, rsa.RSAPrivateKey):
            raise IdentityError("la clé privée existante n'est pas RSA")
        metadata: Dict[str, Any] = {}
        if metadata_path.exists():
            try:
                metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                metadata = {}
        device_id = str(cert.subject.get_attributes_for_oid(NameOID.COMMON_NAME)[0].value)
        if not valid_device_id(device_id):
            raise IdentityError("identifiant du certificat invalide")
        return Identity(device_id, sanitize_device_name(metadata.get("name"), name),
                        metadata.get("deviceType", device_type), key, cert, key_path, cert_path)

    if key_path.exists() or cert_path.exists():
        raise IdentityError("identité incomplète ; supprimer les fichiers ou restaurer la sauvegarde")

    device_id = new_device_id()
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    cert = _make_certificate(device_id, key)
    key_pem = key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    )
    cert_pem = cert.public_bytes(serialization.Encoding.PEM)
    _write_private(key_path, key_pem)
    _write_private(cert_path, cert_pem)
    metadata = {"deviceId": device_id, "name": sanitize_device_name(name), "deviceType": device_type}
    _write_private(metadata_path, json.dumps(metadata, ensure_ascii=False).encode("utf-8"))
    return Identity(device_id, metadata["name"], device_type, key, cert, key_path, cert_path)


def certificates_match(stored_fingerprint: str, certificate_der: bytes) -> bool:
    return hmac.compare_digest(stored_fingerprint.lower(), certificate_fingerprint(certificate_der).lower())
