"""HTTPS for the phone app, with a certificate that the server makes for itself.

No authority vouches for such a certificate, so the app checks its fingerprint instead. It learns the
fingerprint from the QR code that the user scans, together with the address and a one-time code.
"""

from __future__ import annotations

import datetime
import hashlib
import os
import ssl
import threading
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID
from werkzeug.serving import ThreadedWSGIServer, WSGIRequestHandler

NAME = "chatich"
IDLE_SECONDS = 120


def certificate(data_dir: Path) -> tuple[Path, str]:
    """Path of a PEM file with the key and the certificate, and the certificate's SHA-256."""
    path = data_dir / "https.pem"
    if not path.is_file():
        key = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, NAME)])
        now = datetime.datetime.now(datetime.UTC)
        cert = (
            x509.CertificateBuilder()
            .subject_name(name)
            .issuer_name(name)
            .public_key(key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(days=1))
            .not_valid_after(now + datetime.timedelta(days=36500))
            .add_extension(x509.SubjectAlternativeName([x509.DNSName(NAME)]), critical=False)
            .sign(key, hashes.SHA256())
        )
        part = path.with_suffix(".part")
        part.unlink(missing_ok=True)
        with open(os.open(part, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as f:
            f.write(
                key.private_bytes(
                    serialization.Encoding.PEM,
                    serialization.PrivateFormat.PKCS8,
                    serialization.NoEncryption(),
                )
            )
            f.write(cert.public_bytes(serialization.Encoding.PEM))
        part.replace(path)
    cert = x509.load_pem_x509_certificate(path.read_bytes())
    der = cert.public_bytes(serialization.Encoding.DER)
    return path, hashlib.sha256(der).hexdigest()


class _Handler(WSGIRequestHandler):
    timeout = IDLE_SECONDS


class _TlsServer(ThreadedWSGIServer):
    """Shakes hands in the thread of each connection, so that a silent client delays nobody else."""

    daemon_threads = True

    def __init__(self, host: str, port: int, app, cert: Path) -> None:
        super().__init__(host, port, app, handler=_Handler)
        self._tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self._tls.minimum_version = ssl.TLSVersion.TLSv1_2
        self._tls.load_cert_chain(cert)
        self.ssl_context = self._tls

    def get_request(self):
        sock, address = super().get_request()
        sock.settimeout(IDLE_SECONDS)
        return (
            self._tls.wrap_socket(sock, server_side=True, do_handshake_on_connect=False),
            address,
        )

    def handle_error(self, request, client_address) -> None:
        pass  # a refused handshake or a dropped connection; the app's own errors are logged by Flask


def serve(app, data_dir: Path, host: str, port: int, public_port: int | None = None) -> _TlsServer:
    """Start listening in the background. `public_port` is where phones reach `port`, if it differs."""
    cert, fingerprint = certificate(data_dir)
    server = _TlsServer(host, port, app, cert)
    app.extensions["wab_tls"] = {"port": public_port or server.port, "sha256": fingerprint}
    threading.Thread(target=server.serve_forever, name="https", daemon=True).start()
    return server
