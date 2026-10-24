"""TCP deep dive: what the peer's kernel accepting your bytes does and does not tell you.

Four loopback connections, each to a server that misbehaves in a different way, show that a client
sees the same silence for "bytes accepted but never read" and "request processed but no reply".
Then an idempotency key makes the retry safe.

Needs Python 3 and a POSIX system (Linux or macOS). Loopback only (127.0.0.1, ephemeral port),
one server thread, one total deadline, no files written.
Run: python3 tcp.py   (prints OK and exits 0; exits 1 if an expectation fails)

The program cannot see the ACK segment itself (that needs a packet capture). It observes the
receiver's kernel queue with the FIONREAD ioctl, which only proves the peer's TCP holds the bytes.
"""
import fcntl
import socket
import struct
import sys
import termios
import threading
import time

TOTAL_DEADLINE = time.monotonic() + 15.0


def remaining():
    left = TOTAL_DEADLINE - time.monotonic()
    if left <= 0:
        fail("total deadline exceeded")
    return left


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def queued_bytes(sock):
    return struct.unpack("i", fcntl.ioctl(sock, termios.FIONREAD, b"\0\0\0\0"))[0]


def read_line(conn):
    data = b""
    while not data.endswith(b"\n"):
        piece = conn.recv(64)
        if not piece:
            fail("client closed before sending a full line")
        data += piece
    return data.decode().strip()


class Server:
    """Accepts one connection per scripted behaviour, in order."""

    def __init__(self, script):
        self.script = script
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(1)
        self.listener.settimeout(5)
        self.port = self.listener.getsockname()[1]
        self.applied = []          # effects the application really performed
        self.unread_seen = None    # bytes the kernel held while the app had not read
        self.error = None
        self.thread = threading.Thread(target=self.run)

    def run(self):
        try:
            for behaviour, dedupe in self.script:
                conn, _ = self.listener.accept()
                with conn:
                    conn.settimeout(5)
                    self.handle(conn, behaviour, dedupe)
        except BaseException as exc:  # reported to the main thread, not swallowed
            self.error = exc

    def handle(self, conn, behaviour, dedupe):
        if behaviour == "drop-unread":
            # The application never calls recv(); it only looks at what its kernel is holding.
            while queued_bytes(conn) == 0:
                time.sleep(0.01)
                remaining()
            self.unread_seen = queued_bytes(conn)
            return  # close with unread data: the kernel resets the connection
        key = read_line(conn).split()[1]
        if not (dedupe and key in self.applied):
            self.applied.append(key)
        if behaviour == "process-then-drop":
            return  # effect applied, connection dies before any reply
        conn.sendall(b"OK\n")


def call(port, line):
    """One request on a fresh connection. Returns the send result and what the client observed."""
    with socket.socket() as s:
        s.settimeout(min(2.0, remaining()))
        s.connect(("127.0.0.1", port))
        sent = s.send(line)
        try:
            data = s.recv(100)
        except ConnectionResetError:
            return sent, "reset"
        except socket.timeout:
            return sent, "timeout"
        return sent, ("reply" if data else "eof")


def main():
    script = [
        ("drop-unread", False),
        ("process-then-drop", False),
        ("reply", False),
        ("process-then-drop", True),
        ("reply", True),
    ]
    server = Server(script)
    server.thread.start()
    port = server.port

    req = b"CHARGE k1\n"
    sent, seen = call(port, req)
    print(f"A. send returned {sent} of {len(req)}; server kernel held {server.unread_seen} unread bytes; client saw: {seen}")
    if sent != len(req) or server.unread_seen != len(req) or seen not in ("reset", "eof"):
        fail("scenario A")
    if server.applied:
        fail("nothing should have been applied in A")

    sent, seen_b = call(port, b"CHARGE k2\n")
    print(f"B. processed then dropped; client saw: {seen_b}; applied so far: {server.applied}")
    if seen_b not in ("reset", "eof") or server.applied != ["k2"]:
        fail("scenario B")

    sent, seen_c = call(port, b"CHARGE k2\n")
    print(f"C. naive retry of k2 got: {seen_c}; applied: {server.applied}")
    if seen_c != "reply" or server.applied != ["k2", "k2"]:
        fail("scenario C")

    call(port, b"CHARGE k3\n")
    sent, seen_e = call(port, b"CHARGE k3\n")
    print(f"D. same key retried with dedupe: {seen_e}; applied: {server.applied}")
    if seen_e != "reply" or server.applied != ["k2", "k2", "k3"]:
        fail("scenario D")

    server.thread.join(timeout=remaining())
    if server.thread.is_alive():
        fail("server thread did not finish")
    if server.error is not None:
        raise server.error
    server.listener.close()
    print("OK")


if __name__ == "__main__":
    main()
