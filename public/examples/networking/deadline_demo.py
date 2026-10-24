"""Total deadlines versus per-recv timeouts, plus retry multiplication.

Everything binds to 127.0.0.1 on an OS-chosen port and stops by itself.
Standard library only.
"""

import errno
import socket
import threading
import time


class DeadlineExceeded(Exception):
    pass


def drip_server(ready, stop, interval=0.1, total_bytes=30):
    """Send one byte every `interval` seconds, then close."""
    srv = socket.socket()
    srv.bind(("127.0.0.1", 0))
    srv.listen(4)
    srv.settimeout(0.2)
    ready.append(srv.getsockname()[1])
    conns = []
    while not stop.is_set():
        try:
            conn, _ = srv.accept()
        except socket.timeout:
            continue
        conns.append(conn)
        threading.Thread(target=drip, args=(conn, stop, interval, total_bytes), daemon=True).start()
    for conn in conns:
        conn.close()
    srv.close()


def drip(conn, stop, interval, total_bytes):
    try:
        for _ in range(total_bytes):
            if stop.wait(interval):
                break
            conn.sendall(b"x")
    except OSError:
        pass
    finally:
        conn.close()


def read_per_recv(sock, per_recv):
    """Every recv gets a fresh timeout, so a steady trickle never expires."""
    sock.settimeout(per_recv)
    got = 0
    while True:
        chunk = sock.recv(4096)
        if not chunk:
            return got
        got += len(chunk)


def read_with_deadline(sock, total):
    """One monotonic deadline covers the whole read."""
    deadline = time.monotonic() + total
    got = 0
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise DeadlineExceeded(f"gave up after {got} bytes")
        sock.settimeout(remaining)
        try:
            chunk = sock.recv(4096)
        except socket.timeout:
            raise DeadlineExceeded(f"gave up after {got} bytes") from None
        if not chunk:
            return got
        got += len(chunk)


def attempts_through_layers(layers, attempts_each):
    """Count calls reaching a bottom layer that always fails."""
    calls = 0

    def layer(depth):
        nonlocal calls
        if depth == layers:
            calls += 1
            raise RuntimeError("overloaded")
        for _ in range(attempts_each):
            try:
                return layer(depth + 1)
            except RuntimeError:
                continue
        raise RuntimeError("gave up")

    try:
        layer(0)
    except RuntimeError:
        pass
    return calls


def main():
    ready, stop = [], threading.Event()
    thread = threading.Thread(target=drip_server, args=(ready, stop), daemon=True)
    thread.start()
    while not ready:
        time.sleep(0.01)
    port = ready[0]

    print("1. per-recv timeout 0.5 s against a server dripping 1 byte / 0.1 s for 3 s")
    with socket.create_connection(("127.0.0.1", port)) as s:
        t0 = time.monotonic()
        got = read_per_recv(s, 0.5)
        print(f"   returned normally after {time.monotonic() - t0:.1f} s with {got} bytes")

    print("2. same server, total deadline 1.0 s")
    with socket.create_connection(("127.0.0.1", port)) as s:
        t0 = time.monotonic()
        try:
            read_with_deadline(s, 1.0)
        except DeadlineExceeded as exc:
            print(f"   DeadlineExceeded after {time.monotonic() - t0:.1f} s: {exc}")

    print("3. what 'would block' and 'timed out' look like")
    quiet = socket.socket()
    quiet.bind(("127.0.0.1", 0))
    quiet.listen(1)
    client = socket.create_connection(quiet.getsockname())
    peer, _ = quiet.accept()
    client.setblocking(False)
    try:
        client.recv(1)
    except BlockingIOError as exc:
        print(f"   non-blocking recv, no data: errno={errno.errorcode[exc.errno]}")
    client.settimeout(0.2)
    try:
        client.recv(1)
    except socket.timeout as exc:
        print(f"   recv with 0.2 s timeout, no data: {type(exc).__name__}")
    for s in (client, peer, quiet):
        s.close()

    print("4. attempts reaching the bottom layer when every layer retries")
    for layers, attempts in ((3, 3), (3, 4), (5, 3), (1, 3)):
        print(f"   {layers} layer(s) x {attempts} attempts each -> {attempts_through_layers(layers, attempts)} calls")

    stop.set()
    thread.join(2)


if __name__ == "__main__":
    main()
