"""Length-prefixed framing over TCP, with partial I/O and a total deadline.

Every scenario runs on 127.0.0.1 with an OS-chosen port and ends by closing its
sockets and joining its thread. Standard library only. The program exits nonzero if
any scenario does not produce its expected result (expected protocol errors, an
expected deadline and expected delivery are successes, not failures).
"""

import sys

import select
import socket
import struct
import threading
import time

MAX_FRAME = 1024  # refuse anything larger before reading or allocating it


class ProtocolError(Exception):
    pass


class DeadlineExceeded(Exception):
    pass


def recv_exact(sock, n, deadline):
    """Read exactly n bytes, or fail. One monotonic deadline covers all recv calls."""
    parts, got = [], 0
    while got < n:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise DeadlineExceeded(f"{got} of {n} bytes before the deadline")
        sock.settimeout(remaining)
        try:
            chunk = sock.recv(n - got)
        except socket.timeout:
            raise DeadlineExceeded(f"{got} of {n} bytes before the deadline") from None
        if not chunk:
            if got == 0:
                return None
            raise ProtocolError(f"EOF after {got} of {n} bytes")
        parts.append(chunk)
        got += len(chunk)
    return b"".join(parts)


def read_frame(sock, deadline):
    """Return one payload, or None on a clean EOF between frames."""
    header = recv_exact(sock, 4, deadline)
    if header is None:
        return None
    (length,) = struct.unpack("!I", header)
    if length > MAX_FRAME:
        raise ProtocolError(f"frame length {length} exceeds cap {MAX_FRAME}")
    if length == 0:
        return b""
    body = recv_exact(sock, length, deadline)
    if body is None:
        raise ProtocolError("EOF right after a frame header")
    return body


def frame(payload):
    return struct.pack("!I", len(payload)) + payload


def send_all(sock, data, deadline):
    """Non-blocking send loop that survives partial writes; returns (partial_sends, would_block).

    The absolute deadline is checked on every iteration, including after partial progress.
    Python retries a send interrupted by a signal (EINTR) itself, so no explicit EINTR branch.
    """
    sock.setblocking(False)
    view, partial, blocked = memoryview(data), 0, 0
    while view:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise DeadlineExceeded(f"{len(data) - len(view)} of {len(data)} bytes sent")
        try:
            n = sock.send(view)
        except BlockingIOError:
            blocked += 1
            select.select([], [sock], [], remaining)
            continue
        if n == 0:
            raise ProtocolError("send made no progress")
        if n < len(view):
            partial += 1
        view = view[n:]
    return partial, blocked


def run_scenario(peer_fn, reader_fn):
    """Start a peer thread connected over loopback, run the reader, clean up."""
    listener = socket.socket()
    listener.bind(("127.0.0.1", 0))
    listener.listen(1)
    listener.settimeout(5)
    port = listener.getsockname()[1]
    thread = threading.Thread(target=peer_fn, args=(port,))
    thread.start()
    conn = None
    try:
        conn, _ = listener.accept()
        return reader_fn(conn)
    finally:
        if conn is not None:
            conn.close()
        listener.close()
        thread.join(5)
        if thread.is_alive():
            raise RuntimeError("peer thread did not finish")


def peer(script):
    def run(port):
        with socket.create_connection(("127.0.0.1", port)) as s:
            script(s)
    return run


def read_all_frames(conn):
    out, deadline = [], time.monotonic() + 3
    while True:
        payload = read_frame(conn, deadline)
        if payload is None:
            return out
        out.append(payload)


def attempt(label, peer_fn, reader_fn, expect):
    """Print the outcome and return True if it is the expected result or expected exception type."""
    try:
        result = run_scenario(peer_fn, reader_fn)
        print(f"{label}: {result}")
        return result == expect
    except (ProtocolError, DeadlineExceeded) as exc:
        print(f"{label}: {type(exc).__name__}: {exc}")
        return isinstance(expect, type) and isinstance(exc, expect)


def main():
    def coalesced(s):
        s.sendall(frame(b"one") + frame(b"two") + frame(b"three"))

    def dribbled(s):
        for b in frame(b"slowly arriving"):
            s.send(bytes([b]))
            time.sleep(0.002)

    def oversize(s):
        s.sendall(struct.pack("!I", 0x7FFFFFFF) + b"junk")
        time.sleep(0.2)

    def truncated(s):
        s.sendall(struct.pack("!I", 100) + b"x" * 40)

    def drip(s):
        data = frame(b"y" * 30)
        for b in data:
            try:
                s.send(bytes([b]))
            except OSError:
                return
            time.sleep(0.05)

    def header_only(s):
        s.sendall(struct.pack("!I", 100))

    ok = [
        attempt("1. three frames in one send ", peer(coalesced), read_all_frames, [b"one", b"two", b"three"]),
        attempt("2. one frame, byte by byte  ", peer(dribbled), read_all_frames, [b"slowly arriving"]),
        attempt("3. length header of 2 GiB   ", peer(oversize), read_all_frames, ProtocolError),
        attempt("4. EOF mid-frame (40 of 100)", peer(truncated), read_all_frames, ProtocolError),
        attempt("5. drip, 0.5 s total deadline", peer(drip), lambda c: read_frame(c, time.monotonic() + 0.5),
                DeadlineExceeded),
        attempt("6. header says 100, then EOF", peer(header_only), read_all_frames, ProtocolError),
    ]

    def slow_reader(s):
        time.sleep(0.4)
        got = 0
        while True:
            chunk = s.recv(65536)
            if not chunk:
                break
            got += len(chunk)
        result["read"] = got

    result = {}

    def partial_send(conn):
        conn.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 16384)
        data = b"z" * (8 * 1024 * 1024)
        partial, blocked = send_all(conn, data, time.monotonic() + 10)
        conn.shutdown(socket.SHUT_WR)
        return len(data), partial, blocked

    sent, partial, blocked = run_scenario(peer(slow_reader), partial_send)
    delivered = result.get("read") == sent
    print(f"7. 8 MiB to a slow reader: partial sends seen={partial > 0}, would-block seen={blocked > 0}, "
          f"all bytes delivered={delivered}")
    ok.append(delivered)
    if not all(ok):
        print("FAILED: a scenario did not produce its expected result")
        sys.exit(1)


if __name__ == "__main__":
    main()
