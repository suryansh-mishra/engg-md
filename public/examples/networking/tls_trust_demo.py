"""TLS 1.3 on loopback with a throwaway CA: hostname checks, trust, and mutual TLS versus authorization.

Needs the `openssl` command line tool to create short-lived demo certificates in a temporary
folder under the current directory, which is deleted at the end. Binds only 127.0.0.1.
Run: python3 tls_trust_demo.py
"""

import os
import shutil
import socket
import ssl
import subprocess
import sys
import threading

WORK = ".tls-demo"


def run(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def write(path, text):
    with open(os.path.join(WORK, path), "w") as f:
        f.write(text)


def make_pki():
    os.makedirs(WORK)
    w = lambda name: os.path.join(WORK, name)
    write("ca.cnf", "[v3]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\n"
                    "subjectKeyIdentifier=hash\n")
    write("server.cnf", "[v3]\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\n"
                        "extendedKeyUsage=serverAuth\nsubjectAltName=DNS:service.demo.test,IP:127.0.0.1\n"
                        "subjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n")
    write("client.cnf", "[v3]\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\n"
                        "extendedKeyUsage=clientAuth\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n")
    for name in ("ca", "server", "client", "other"):
        run("openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", w(name + ".key"))
    run("openssl", "req", "-x509", "-new", "-key", w("ca.key"), "-subj", "/CN=Demo Root CA", "-days", "2",
        "-extensions", "v3", "-config", w("ca.cnf"), "-out", w("ca.crt"))
    for name, cn in (("server", "service.demo.test"), ("client", "reports-batch"), ("other", "other-service")):
        cfg = "server.cnf" if name == "server" else "client.cnf"
        run("openssl", "req", "-new", "-key", w(name + ".key"), "-subj", "/CN=" + cn, "-out", w(name + ".csr"))
        run("openssl", "x509", "-req", "-in", w(name + ".csr"), "-CA", w("ca.crt"), "-CAkey", w("ca.key"),
            "-CAcreateserial", "-days", "2", "-extfile", w(cfg), "-extensions", "v3", "-out", w(name + ".crt"))


def serve(listener, ctx, results, count):
    for _ in range(count):
        try:
            raw, _ = listener.accept()
        except OSError:
            return
        raw.settimeout(3)
        try:
            with ctx.wrap_socket(raw, server_side=True) as conn:
                peer = conn.getpeercert()
                subject = dict(x[0] for x in peer["subject"])["commonName"] if peer else None
                data = conn.recv(100)
                allowed = subject == "reports-batch"
                conn.sendall(b"ok" if allowed or subject is None else b"forbidden")
                results.append((subject, data))
        except (ssl.SSLError, OSError) as exc:
            results.append(("handshake failed", type(exc).__name__))


def client_try(label, port, hostname, cafile, certfile=None):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    if cafile:
        ctx.load_verify_locations(cafile)
    if certfile:
        ctx.load_cert_chain(certfile, certfile.replace(".crt", ".key"))
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=3) as raw:
            with ctx.wrap_socket(raw, server_hostname=hostname) as conn:
                print(f"{label}: handshake ok, {conn.version()}, {conn.cipher()[0]}")
                conn.sendall(b"hello")
                reply = conn.recv(100)
                print(f"{label}: first read -> {reply!r}")
                return reply
    except ssl.SSLCertVerificationError as exc:
        print(f"{label}: SSLCertVerificationError: {exc.verify_message}")
        return "verify-error"
    except (ssl.SSLError, OSError) as exc:
        print(f"{label}: {type(exc).__name__} on connect or first read: {str(exc)[:70]}")
        return "tls-error"


def main():
    if os.path.exists(WORK):
        shutil.rmtree(WORK)
    make_pki()
    w = lambda name: os.path.join(WORK, name)
    try:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.load_cert_chain(w("server.crt"), w("server.key"))
        listener = socket.socket()
        listener.bind(("127.0.0.1", 0))
        listener.listen(8)
        port = listener.getsockname()[1]
        results = []
        t = threading.Thread(target=serve, args=(listener, ctx, results, 3), daemon=True)
        t.start()
        got = [
            client_try("1 trusted CA, right name", port, "service.demo.test", w("ca.crt")),
            client_try("2 trusted CA, wrong name", port, "other.demo.test", w("ca.crt")),
            client_try("3 default trust store    ", port, "service.demo.test", None),
        ]
        t.join(timeout=5)
        listener.close()
        if t.is_alive():
            sys.exit("server thread did not finish")

        ctx.verify_mode = ssl.CERT_REQUIRED
        ctx.load_verify_locations(w("ca.crt"))
        listener = socket.socket()
        listener.bind(("127.0.0.1", 0))
        listener.listen(8)
        port = listener.getsockname()[1]
        results.clear()
        t = threading.Thread(target=serve, args=(listener, ctx, results, 3), daemon=True)
        t.start()
        got += [
            client_try("4 mTLS, no client cert  ", port, "service.demo.test", w("ca.crt")),
            client_try("5 mTLS, valid client cert", port, "service.demo.test", w("ca.crt"), w("client.crt")),
            client_try("6 mTLS, valid cert, not allowed", port, "service.demo.test", w("ca.crt"), w("other.crt")),
        ]
        t.join(timeout=5)
        listener.close()
        if t.is_alive():
            sys.exit("server thread did not finish")
        print("server saw:", results)
    finally:
        shutil.rmtree(WORK, ignore_errors=True)
    expected = [b"ok", "verify-error", "verify-error", "tls-error", b"ok", b"forbidden"]
    if got != expected:
        print(f"UNEXPECTED outcomes: {got}")
        sys.exit(1)


if __name__ == "__main__":
    main()
