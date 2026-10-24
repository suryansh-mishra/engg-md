"""Connection pool behavior against a loopback backend, plus a connection-level balancing model.

Part 1 uses real sockets on 127.0.0.1 (OS-chosen port) and a backend that closes idle connections.
Part 2 is arithmetic: no network.
Run: python3 pool_and_balancer_demo.py
"""

import select
import socket
import threading
import time
from collections import deque

IDLE_CLOSE_S = 0.3


class Backend:
    """Answers one line per request on persistent connections and drops connections idle for 0.3 s."""

    def __init__(self):
        self.sock = socket.socket()
        self.sock.bind(("127.0.0.1", 0))
        self.sock.listen(16)
        self.sock.settimeout(0.1)
        self.stop = threading.Event()
        self.lock = threading.Lock()
        self.accepted = 0
        self.open_now = 0
        self.open_max = 0
        self.threads = []
        self.acceptor = threading.Thread(target=self.accept_loop)
        self.acceptor.start()

    @property
    def port(self):
        return self.sock.getsockname()[1]

    def accept_loop(self):
        while not self.stop.is_set():
            try:
                conn, _ = self.sock.accept()
            except socket.timeout:
                continue
            with self.lock:
                self.accepted += 1
                self.open_now += 1
                self.open_max = max(self.open_max, self.open_now)
            worker = threading.Thread(target=self.serve, args=(conn,))
            worker.start()
            self.threads.append(worker)

    def serve(self, conn):
        try:
            while not self.stop.is_set():
                readable, _, _ = select.select([conn], [], [], IDLE_CLOSE_S)
                if not readable:
                    return  # idle too long: close
                data = conn.recv(100)
                if not data:
                    return
                conn.sendall(b"pong\n")
        finally:
            conn.close()
            with self.lock:
                self.open_now -= 1

    def close(self):
        self.stop.set()
        self.acceptor.join()
        for worker in self.threads:
            worker.join()
        self.sock.close()


class Pool:
    """At most `size` connections. acquire() waits a bounded time; validate=True checks idle sockets first."""

    def __init__(self, port, size, validate):
        self.port, self.validate = port, validate
        self.slots = threading.BoundedSemaphore(size)
        self.idle = deque()
        self.lock = threading.Lock()

    def acquire(self, wait_s):
        if not self.slots.acquire(timeout=wait_s):
            return None
        while True:
            with self.lock:
                conn = self.idle.popleft() if self.idle else None
            if conn is None:
                return socket.create_connection(("127.0.0.1", self.port), timeout=1)
            if self.validate and select.select([conn], [], [], 0)[0]:
                conn.close()  # readable while idle means the peer closed it
                continue
            return conn

    def release(self, conn):
        with self.lock:
            self.idle.append(conn)
        self.slots.release()

    def close(self):
        for conn in self.idle:
            conn.close()


def request(conn):
    try:
        conn.sendall(b"ping\n")
        return "ok" if conn.recv(100) == b"pong\n" else "closed by peer before reply"
    except OSError as exc:
        return f"error: {type(exc).__name__}"


def part1():
    print("-- part 1a: 6 threads x 3 requests through a pool of 2 --")
    backend = Backend()
    pool = Pool(backend.port, size=2, validate=True)
    results = []

    def worker():
        for _ in range(3):
            conn = pool.acquire(2.0)
            results.append(request(conn))
            pool.release(conn)

    threads = [threading.Thread(target=worker) for _ in range(6)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    print(f"requests ok: {results.count('ok')}/18, connections accepted: {backend.accepted}, "
          f"most open at once: {backend.open_max}")

    print("\n-- part 1b: pool exhausted, bounded wait --")
    held = pool.acquire(1.0), pool.acquire(1.0)
    start = time.monotonic()
    extra = pool.acquire(0.2)
    print(f"third acquire with size-2 pool fully checked out: {'None (gave up)' if extra is None else 'got one'} "
          f"after about {time.monotonic() - start:.1f} s")
    for conn in held:
        pool.release(conn)
    pool.close()

    print("\n-- part 1c: connection sits idle past the backend's idle timeout --")
    for validate in (False, True):
        pool = Pool(backend.port, size=1, validate=validate)
        conn = pool.acquire(1.0)
        first = request(conn)
        pool.release(conn)
        time.sleep(IDLE_CLOSE_S + 0.3)
        conn = pool.acquire(1.0)
        second = request(conn)
        pool.release(conn)
        pool.close()
        print(f"validate_idle={validate!s:<5}: first={first}, after idle gap={second}")
    backend.close()


def part2():
    print("\n-- part 2: balancing connections versus balancing requests (model) --")
    requests_per_client = [90, 10, 10, 10]
    per_connection = [0, 0]
    for index, count in enumerate(requests_per_client):
        per_connection[index % 2] += count  # each client's one long-lived connection is pinned to a backend
    total = sum(requests_per_client)
    per_request = [total // 2, total - total // 2]
    print(f"client request counts: {requests_per_client}")
    print(f"round robin per connection -> backend loads {per_connection}")
    print(f"round robin per request    -> backend loads {per_request}")


if __name__ == "__main__":
    part1()
    part2()
