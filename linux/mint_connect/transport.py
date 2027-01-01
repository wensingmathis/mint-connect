"""TLS mutuel avec TOFU initial et pinning après association."""
from __future__ import annotations

import hashlib
import hmac
import socket
import threading
from typing import Optional

try:
    from OpenSSL import SSL, crypto
except ImportError as exc:  # message clair pour une installation DEB incomplète
    raise RuntimeError("pyOpenSSL est requis (paquet python3-openssl)") from exc

from cryptography import x509

from .crypto import Identity, certificate_fingerprint, certificates_match
from .store import DeviceStore


class TransportError(RuntimeError):
    pass


class TlsChannel:
    """Connexion TLS déjà établie autour d'un socket TCP.

    Le callback de vérification est deliberately permissif uniquement si le pair
    n'est pas associé. Dans ce cas, aucune commande fonctionnelle n'est acceptée
    par le manager avant l'association utilisateur.
    """

    def __init__(self, raw_socket: socket.socket, identity: Identity, store: DeviceStore,
                 expected_peer_id: Optional[str] = None, server_side: bool = False,
                 timeout: float = 15.0):
        self._socket = raw_socket
        # pyOpenSSL attend un socket bloquant pendant le handshake. Un timeout
        # Python le passerait en mode non bloquant et provoquerait WantReadError.
        self._socket.setblocking(True)
        self._timeout = timeout
        self.identity = identity
        self.store = store
        self.expected_peer_id = expected_peer_id
        self.server_side = server_side
        self.peer_certificate_der: Optional[bytes] = None
        self.peer_fingerprint: Optional[str] = None
        self.peer_common_name: Optional[str] = None
        self._write_lock = threading.Lock()
        method = SSL.TLS_SERVER_METHOD if server_side else SSL.TLS_CLIENT_METHOD
        self._context = SSL.Context(method)
        self._context.set_min_proto_version(SSL.TLS1_2_VERSION)
        self._context.use_privatekey_file(str(identity.key_path))
        self._context.use_certificate_file(str(identity.cert_path))
        verify_flags = SSL.VERIFY_PEER
        if server_side:
            verify_flags |= SSL.VERIFY_FAIL_IF_NO_PEER_CERT
        self._context.set_verify(verify_flags, self._verify_peer)
        self._connection = SSL.Connection(self._context, raw_socket)
        if server_side:
            self._connection.set_accept_state()
        else:
            self._connection.set_connect_state()

    def _verify_peer(self, _connection, certificate, _error_number, depth, _preverified) -> bool:
        # Seuls les certificats auto-signés de niveau feuille sont attendus.
        if certificate is None or depth != 0:
            return False
        der = crypto.dump_certificate(crypto.FILETYPE_ASN1, certificate)
        fingerprint = certificate_fingerprint(der)
        record = self.store.get(self.expected_peer_id) if self.expected_peer_id else None
        if record and record.paired:
            return bool(record.fingerprint) and hmac.compare_digest(record.fingerprint.lower(), fingerprint.lower())
        # TOFU : l'association applicative reste obligatoire avant les plugins.
        return True

    def handshake(self) -> "TlsChannel":
        watchdog = threading.Timer(self._timeout, self._socket.close)
        watchdog.daemon = True
        watchdog.start()
        try:
            self._connection.do_handshake()
            certificate = self._connection.get_peer_certificate()
            if certificate is None:
                raise TransportError("certificat pair absent")
            self.peer_certificate_der = crypto.dump_certificate(crypto.FILETYPE_ASN1, certificate)
            self.peer_fingerprint = certificate_fingerprint(self.peer_certificate_der)
            self.peer_common_name = certificate.get_subject().CN
            if not self.peer_common_name or (self.expected_peer_id and self.peer_common_name != self.expected_peer_id):
                raise TransportError("CN du certificat différent du pair attendu")
            # Pour une connexion entrante, l'identité chiffrée sera vérifiée après
            # le handshake ; ici on couvre au moins le cas sortant connu.
            record = self.store.get(self.expected_peer_id) if self.expected_peer_id else None
            if record and record.paired and not certificates_match(record.fingerprint, self.peer_certificate_der):
                raise TransportError("empreinte du certificat ne correspond pas au pair associé")
            return self
        except (SSL.Error, OSError, TransportError) as exc:
            self.close()
            if isinstance(exc, TransportError):
                raise
            raise TransportError(f"échec TLS: {exc}") from exc
        finally:
            watchdog.cancel()

    @property
    def peer_public_key_bytes(self) -> bytes:
        if not self.peer_certificate_der:
            raise TransportError("handshake non effectué")
        certificate = x509.load_der_x509_certificate(self.peer_certificate_der)
        from cryptography.hazmat.primitives import serialization
        return certificate.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo
        )

    def recv(self, size: int) -> bytes:
        try:
            return self._connection.recv(size)
        except SSL.ZeroReturnError:
            return b""
        except (SSL.SysCallError, SSL.WantReadError, SSL.WantWriteError, OSError) as exc:
            if isinstance(exc, SSL.WantReadError) or isinstance(exc, SSL.WantWriteError):
                raise
            raise EOFError(str(exc)) from exc

    def sendall(self, data: bytes) -> None:
        with self._write_lock:
            try:
                self._connection.sendall(data)
            except (SSL.Error, OSError) as exc:
                raise EOFError(str(exc)) from exc

    def close(self) -> None:
        try:
            self._connection.shutdown()
        except Exception:
            pass
        try:
            self._socket.close()
        except Exception:
            pass

    def __enter__(self) -> "TlsChannel":
        return self

    def __exit__(self, *_args) -> None:
        self.close()
