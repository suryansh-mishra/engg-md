"""A toy RPC on 127.0.0.1 that shows deadline, cancellation and non-rollback semantics.

This is not gRPC. It borrows two ideas from the gRPC docs: the client sends a relative timeout
(the grpc-timeout header form: up to 8 digits plus a unit) and the server must notice cancellation itself.
Run: python3 deadline_cancel_demo.py
"""

import select
import socket
import sys
import threading
import time

UNITS = (("n", 1e-9), ("u", 1e-6), ("m", 1e-3), ("S", 1.0), ("M", 60.0), ("H", 3600.0))


def encode_timeout(seconds):
    """Coarsest unit that holds the value exactly in at most 8 digits (the header only limits the digits)."""
    for suffix, scale in reversed(UNITS):
        value = round(seconds / scale)
        if 1 <= value <= 99_999_999 and abs(value * scale - seconds) < 1e-12:
            return f"{value}{suffix}"
    return "99999999H"


def decode_timeout(text):
    scale = dict(UNITS)[text[-1]]
    return int(text[:-1]) * scale


class Server:
    def __init__(self, dedupe):
        self.ledger = []
        self.seen = set()
        self.dedupe = dedupe
        self.log = []
        self.sock = socket.socket()
        self.sock.bind(("127.0.0.1", 0))
        self.sock.listen(4)
        self.sock.settimeout(0.2)
        self.stop = threading.Event()
        self.thread = threading.Thread(target=self.run)
        self.thread.start()

    @property
    def port(self):
        return self.sock.getsockname()[1]

    def run(self):
        workers = []
        while not self.stop.is_set():
            try:
                conn, _ = self.sock.accept()
            except socket.timeout:
                continue
            worker = threading.Thread(target=self.handle, args=(conn,))
            worker.start()
            workers.append(worker)
        for worker in workers:
            worker.join()
        self.sock.close()

    def handle(self, conn):
        with conn:
            key, header = conn.recv(200).decode().split()
            deadline = time.monotonic() + decode_timeout(header)
            if self.dedupe and key in self.seen:
                conn.sendall(b"OK (duplicate ignored)\n")
                return
            self.seen.add(key)
            self.ledger.append(key)  # the side effect: nothing below rolls it back
            for _ in range(8):
                readable, _, _ = select.select([conn], [], [], 0.05)
                if readable and conn.recv(1) == b"":
                    self.log.append(f"{key}: client went away, stopped working")
                    return
                if time.monotonic() > deadline:
                    self.log.append(f"{key}: deadline passed, stopped working")
                    return
            conn.sendall(b"OK\n")
            self.log.append(f"{key}: finished")


def call(port, key, timeout_s):
    """Client with one total deadline for the whole call; returns the reply or 'DEADLINE_EXCEEDED'."""
    deadline = time.monotonic() + timeout_s
    sock = socket.create_connection(("127.0.0.1", port), timeout=1)
    try:
        sock.sendall(f"{key} {encode_timeout(timeout_s)}".encode())
        while True:
            left = deadline - time.monotonic()
            if left <= 0:
                return "DEADLINE_EXCEEDED"
            readable, _, _ = select.select([sock], [], [], left)
            if readable:
                return sock.recv(100).decode().strip() or "UNAVAILABLE"
    finally:
        sock.close()


def run_scenario(title, dedupe):
    server = Server(dedupe)
    try:
        first = call(server.port, "pay-17", 0.15)
        time.sleep(0.2)
        retry = call(server.port, "pay-17", 1.0)
    finally:
        server.stop.set()
        server.thread.join(5)
    print(title)
    print(f"  first call (0.15 s deadline): {first}")
    print(f"  retry with the same key     : {retry}")
    print(f"  server log                  : {server.log}")
    print(f"  ledger entries              : {len(server.ledger)}")
    return first, len(server.ledger), server.thread.is_alive()


def clock_skew_example():
    print("\nAbsolute deadline versus remaining timeout (arithmetic, no network):")
    deadline_on_client_clock = 1000.0 + 2.0
    skew = 5.0
    now_on_server_clock = 1000.4 + skew
    wrong_budget = deadline_on_client_clock - now_on_server_clock
    right_budget = 2.0 - 0.4
    print(f"  server clock is {skew} s fast; budget from absolute deadline = {wrong_budget:.1f} s")
    print(f"  budget from a relative timeout with elapsed time removed  = {right_budget:.1f} s")
    print("  header examples:", encode_timeout(1.5), encode_timeout(0.25), encode_timeout(90), encode_timeout(1e-4))


if __name__ == "__main__":
    one = run_scenario("Scenario 1: no deduplication", dedupe=False)
    two = run_scenario("\nScenario 2: server remembers the idempotency key", dedupe=True)
    clock_skew_example()
    expected = [("DEADLINE_EXCEEDED", 2, False), ("DEADLINE_EXCEEDED", 1, False)]
    if [one, two] != expected:
        print(f"UNEXPECTED results: {[one, two]}")
        sys.exit(1)
