"""TLS deep dive: encryption, named-peer authentication, and tamper detection are separate checks.

Runs real TLS (Python's ssl module over OpenSSL) between a client and a server that are connected by
in-memory buffers, so no socket, port, thread or network is involved. Five experiments:
  1. verifying client + real server: handshake, encrypted application data
  2. same client + impostor with the right name but an untrusted issuer: handshake refused
  3. same client expecting a different name: handshake refused although the certificate is trusted
  4. NON-verifying client + impostor: handshake succeeds, and the impostor reads the plaintext
  5. one flipped ciphertext bit after the handshake: the record is rejected, not decoded

Needs: Python 3.10+ with ssl, and the `openssl` command line tool to create throwaway certificates.
The certificates live in ./.tls-deep-dive-pki, which the program creates (it refuses to run if the
folder already exists) and deletes when it finishes. It never touches other paths.
Run: python3 tls.py   (prints OK and exits 0; exits 1 if an expectation fails, 2 without openssl)
"""
import os
import shutil
import ssl
import subprocess
import sys

PKI = ".tls-deep-dive-pki"
NAME = "pay.demo.test"


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def sh(*args):
    subprocess.run(args, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)


def path(name):
    return os.path.join(PKI, name)


def write(name, text):
    with open(path(name), "w") as f:
        f.write(text)


def make_ca(tag):
    sh("openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", path(tag + ".key"))
    write(tag + ".cnf", "[v3]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign\n"
                        "subjectKeyIdentifier=hash\n")
    sh("openssl", "req", "-x509", "-new", "-key", path(tag + ".key"), "-subj", "/CN=" + tag, "-days", "2",
       "-extensions", "v3", "-config", path(tag + ".cnf"), "-out", path(tag + ".crt"))


def make_leaf(tag, ca):
    sh("openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", path(tag + ".key"))
    write(tag + ".cnf", "[v3]\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\n"
                        "extendedKeyUsage=serverAuth\nsubjectAltName=DNS:" + NAME + "\n"
                        "subjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n")
    sh("openssl", "req", "-new", "-key", path(tag + ".key"), "-subj", "/CN=" + NAME, "-out", path(tag + ".csr"))
    sh("openssl", "x509", "-req", "-in", path(tag + ".csr"), "-CA", path(ca + ".crt"), "-CAkey", path(ca + ".key"),
       "-CAcreateserial", "-days", "2", "-extfile", path(tag + ".cnf"), "-extensions", "v3", "-out", path(tag + ".crt"))


class Endpoint:
    def __init__(self, ctx, server_side, hostname=None):
        self.incoming = ssl.MemoryBIO()
        self.outgoing = ssl.MemoryBIO()
        self.tls = ctx.wrap_bio(self.incoming, self.outgoing, server_side=server_side, server_hostname=hostname)
        self.error = None
        self.done = False

    def step(self):
        if self.done or self.error:
            return
        try:
            self.tls.do_handshake()
            self.done = True
        except ssl.SSLWantReadError:
            pass
        except ssl.SSLError as exc:
            self.error = exc


def handshake(client, server):
    for _ in range(40):  # bounded: a handshake needs only a few flights
        for side, peer in ((client, server), (server, client)):
            side.step()
            data = side.outgoing.read()
            if data:
                peer.incoming.write(data)
        if (client.done and server.done) or client.error:
            break
    for _ in range(3):  # let a client alert reach the server so it records its own failure
        data = client.outgoing.read()
        if data:
            server.incoming.write(data)
            server.step()


def server_ctx(tag):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(path(tag + ".crt"), path(tag + ".key"))
    return ctx


def verifying_client_ctx():
    ctx = ssl.create_default_context(cafile=path("demo-root.crt"))
    return ctx


def unverified_client_ctx():
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


def connect(client_ctx, server_tag, expected_name):
    client = Endpoint(client_ctx, False, expected_name)
    server = Endpoint(server_ctx(server_tag), True)
    handshake(client, server)
    return client, server


def send_secret(client, server, text):
    client.tls.write(text)
    record = client.outgoing.read()
    server.incoming.write(record)
    return record, server.tls.read(100)


def experiments():
    secret = b"transfer 500 to account 42"

    client, server = connect(verifying_client_ctx(), "real", NAME)
    if not (client.done and server.done):
        fail("experiment 1: handshake did not complete")
    record, seen = send_secret(client, server, secret)
    print(f"1. {client.tls.version()} verified peer CN={dict(x[0] for x in client.tls.getpeercert()['subject'])['commonName']}; "
          f"record header {record[:3].hex()} len {len(record)}; plaintext visible on wire: {secret in record}; server read: {seen == secret}")
    if secret in record or seen != secret or record[0] != 0x17:
        fail("experiment 1")

    client, server = connect(verifying_client_ctx(), "impostor", NAME)
    reason = getattr(client.error, "verify_message", None)
    print(f"2. impostor with the right name, untrusted issuer: {type(client.error).__name__}: {reason}")
    if not isinstance(client.error, ssl.SSLCertVerificationError) or client.done:
        fail("experiment 2")

    client, server = connect(verifying_client_ctx(), "real", "billing.demo.test")
    print(f"3. trusted certificate, wrong expected name: {type(client.error).__name__}: {getattr(client.error, 'verify_message', None)}")
    if not isinstance(client.error, ssl.SSLCertVerificationError) or client.done:
        fail("experiment 3")

    client, server = connect(unverified_client_ctx(), "impostor", None)
    if not (client.done and server.done):
        fail("experiment 4: handshake with the impostor should complete")
    record, seen = send_secret(client, server, secret)
    print(f"4. non-verifying client + impostor: {client.tls.version()} handshake ok; wire is ciphertext: {secret not in record}; "
          f"the impostor read the plaintext: {seen == secret}")
    if secret in record or seen != secret:
        fail("experiment 4")

    client, server = connect(verifying_client_ctx(), "real", NAME)
    client.tls.write(secret)
    record = bytearray(client.outgoing.read())
    record[-1] ^= 0x01  # flip one bit of the authentication tag
    server.incoming.write(bytes(record))
    try:
        server.tls.read(100)
    except ssl.SSLError as exc:
        print(f"5. one flipped bit in a record: server raised {type(exc).__name__} ({exc.reason}); nothing was delivered")
    else:
        fail("experiment 5: tampered record was accepted")


def main():
    if shutil.which("openssl") is None:
        print("This example needs the openssl command line tool.")
        sys.exit(2)
    os.mkdir(PKI)  # fails if it already exists, so only a folder this run created is ever removed
    try:
        make_ca("demo-root")
        make_ca("rogue-root")
        make_leaf("real", "demo-root")
        make_leaf("impostor", "rogue-root")
        experiments()
    finally:
        shutil.rmtree(PKI)
    print("OK")


if __name__ == "__main__":
    main()
