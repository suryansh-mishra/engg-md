"""A bounded network-failure lab on loopback.

Each scenario starts a small misbehaving server on 127.0.0.1 (OS-chosen port),
runs one probe that climbs a diagnostic ladder (connect, send, read with a total
deadline), and compares the classification with what was anticipated first.
Everything is closed and joined at the end; the whole run takes a few seconds.
Standard library only. Python 3.10 or newer. Exits nonzero if any scenario's observed
classification is not among the anticipated ones.
"""

import errno
import sys
import socket
import struct
import threading
import time

MAX_FRAME = 1024


def frame(payload):
    return struct.pack("!I", len(payload)) + payload


class ReadFailure(Exception):
    def __init__(self, kind, detail):
        super().__init__(detail)
        self.kind = kind


def recv_exact(sock, n, deadline, already=0):
    got = bytearray()
    while len(got) < n:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise ReadFailure("deadline", f"{already + len(got)} bytes arrived before the deadline")
        sock.settimeout(remaining)
        try:
            chunk = sock.recv(n - len(got))
        except TimeoutError:
            raise ReadFailure("deadline", f"{already + len(got)} bytes arrived before the deadline") from None
        if not chunk:
            raise ReadFailure("eof", f"EOF after {already + len(got)} bytes")
        got += chunk
    return bytes(got)


def read_reply(sock, deadline):
    header = recv_exact(sock, 4, deadline)
    (length,) = struct.unpack("!I", header)
    if length > MAX_FRAME:
        raise ReadFailure("too-large", f"length {length}")
    try:
        return recv_exact(sock, length, deadline, already=4)
    except ReadFailure as exc:
        if exc.kind == "eof":
            raise ReadFailure("eof-mid-frame", f"EOF inside a {length}-byte frame; {exc}") from None
        raise


def probe(port, connect_timeout=0.5, total=1.0):
    """Return (classification, evidence). One total deadline covers the whole exchange."""
    deadline = time.monotonic() + total
    try:
        sock = socket.create_connection(("127.0.0.1", port), timeout=connect_timeout)
    except ConnectionRefusedError:
        return "refused", "connect: ECONNREFUSED (a reset answered the SYN: no listener, or a policy that rejects)"
    except ConnectionResetError:
        return "connect reset", "connect: ECONNRESET"
    except TimeoutError:
        return "connect timeout", f"no handshake within {connect_timeout} s"
    except OSError as exc:
        return "connect error", errno.errorcode.get(exc.errno, str(exc))
    with sock:
        step = "send"
        try:
            sock.sendall(frame(b"ping"))
            step = "read"
            reply = read_reply(sock, deadline)
        except ReadFailure as exc:
            if exc.kind == "deadline":
                if str(exc).startswith("0 "):
                    return "silent peer", "connected and sent, no bytes back: " + str(exc)
                return "slow peer", str(exc)
            if exc.kind == "eof" and str(exc).endswith(" 0 bytes"):
                return "closed without reply", str(exc)
            return exc.kind, str(exc)
        except (ConnectionResetError, BrokenPipeError) as exc:
            return "reset by peer", f"{type(exc).__name__} during {step}, after connect succeeded"
        return "ok", f"reply {reply!r}"


def serve_healthy(conn, stop):
    read_reply(conn, time.monotonic() + 1)
    conn.sendall(frame(b"pong"))


def serve_silent(conn, stop):
    read_reply(conn, time.monotonic() + 1)
    stop.wait(2)


def serve_short_frame(conn, stop):
    read_reply(conn, time.monotonic() + 1)
    conn.sendall(struct.pack("!I", 50) + b"x" * 10)


def serve_reset(conn, stop):
    read_reply(conn, time.monotonic() + 1)
    conn.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))


def serve_drip(conn, stop):
    read_reply(conn, time.monotonic() + 1)
    for byte in frame(b"y" * 30):
        if stop.wait(0.05):
            return
        conn.sendall(bytes([byte]))


class Server:
    def __init__(self, handler, backlog=8, accept=True):
        self.stop = threading.Event()
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(backlog)
        self.listener.settimeout(0.1)
        self.port = self.listener.getsockname()[1]
        self.handler, self.accept = handler, accept
        self.thread = threading.Thread(target=self.loop)
        self.thread.start()

    def loop(self):
        while not self.stop.is_set():
            if not self.accept:
                self.stop.wait(0.1)
                continue
            try:
                conn, _ = self.listener.accept()
            except TimeoutError:
                continue
            try:
                self.handler(conn, self.stop)
            except (OSError, ReadFailure):
                pass
            finally:
                conn.close()

    def close(self):
        self.stop.set()
        self.thread.join(5)
        self.listener.close()


def unused_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def run_scenario(name, anticipated, setup):
    server, cleanup, port = setup()
    try:
        t0 = time.monotonic()
        kind, evidence = probe(port)
        elapsed = time.monotonic() - t0
    finally:
        cleanup()
        if server:
            server.close()
    mark = "match" if kind in anticipated else "DIFFERENT"
    print(f"{name:<22} anticipated: {' or '.join(anticipated):<32} observed: {kind:<22} {elapsed:4.1f} s  [{mark}]")
    print(f"{'':<22} evidence: {evidence}")
    return kind in anticipated


def with_server(handler):
    def setup():
        server = Server(handler)
        return server, lambda: None, server.port
    return setup


def refused_setup():
    return None, lambda: None, unused_port()


def queue_full_setup():
    server = Server(handler=None, backlog=1, accept=False)
    holders = []
    for _ in range(4):
        s = socket.socket()
        s.setblocking(False)
        s.connect_ex(("127.0.0.1", server.port))
        holders.append(s)
    time.sleep(0.2)

    def cleanup():
        for s in holders:
            s.close()
    return server, cleanup, server.port


def main():
    scenarios = [
        ("healthy", ["ok"], with_server(serve_healthy)),
        ("nothing listening", ["refused"], refused_setup),
        # Platform-dependent: a full accept queue can look like a timeout, a reset, or (Linux, per its
# documentation, not run here) a locally connected socket whose peer stays silent.
        ("accept queue full", ["connect timeout", "connect reset", "reset by peer", "silent peer"], queue_full_setup),
        ("accepts, never answers", ["silent peer"], with_server(serve_silent)),
        ("EOF inside a frame", ["eof-mid-frame"], with_server(serve_short_frame)),
        ("RST instead of reply", ["reset by peer"], with_server(serve_reset)),
        ("slow drip, 1 s total", ["slow peer"], with_server(serve_drip)),
    ]
    matched = sum(run_scenario(*s) for s in scenarios)
    print(f"{matched} of {len(scenarios)} scenarios matched what was anticipated")
    if matched != len(scenarios):
        print("FAILED: at least one scenario was not among its anticipated outcomes")
        sys.exit(1)


if __name__ == "__main__":
    main()
