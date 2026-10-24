"""A bounded queue and worker pool versus an unbounded queue, on loopback.

Arrival rate is higher than capacity. The client gives up after CLIENT_DEADLINE.
Binds only to 127.0.0.1 on an OS-chosen port; every thread is joined at the end.
Standard library only. Timings vary a little between runs.
"""

import queue
import socket
import threading
import time

WORKERS = 2
SERVICE_TIME = 0.05  # seconds of "work" per request
REQUESTS = 80
SPACING = 0.01  # seconds between arrivals -> 100 requests/s offered
CLIENT_DEADLINE = 0.5


class Server:
    def __init__(self, queue_limit):
        self.jobs = queue.Queue(maxsize=queue_limit)
        self.stop = threading.Event()
        self.executed = 0
        self.rejected = 0
        self.max_depth = 0
        self.lock = threading.Lock()
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(128)
        self.listener.settimeout(0.1)
        self.port = self.listener.getsockname()[1]
        self.threads = [threading.Thread(target=self.accept_loop)]
        self.threads += [threading.Thread(target=self.worker) for _ in range(WORKERS)]
        for t in self.threads:
            t.start()

    def accept_loop(self):
        while not self.stop.is_set():
            try:
                conn, _ = self.listener.accept()
            except socket.timeout:
                continue
            conn.settimeout(1.0)
            try:
                conn.recv(64)
                self.jobs.put_nowait(conn)
                with self.lock:
                    self.max_depth = max(self.max_depth, self.jobs.qsize())
            except queue.Full:
                with self.lock:
                    self.rejected += 1
                self.reply(conn, b"BUSY\n")
            except OSError:
                conn.close()

    def worker(self):
        while not self.stop.is_set():
            try:
                conn = self.jobs.get(timeout=0.1)
            except queue.Empty:
                continue
            time.sleep(SERVICE_TIME)
            with self.lock:
                self.executed += 1
            self.reply(conn, b"OK\n")
            self.jobs.task_done()

    @staticmethod
    def reply(conn, data):
        try:
            conn.sendall(data)
        except OSError:
            pass
        finally:
            conn.close()

    def drain_and_stop(self, patience=5.0):
        end = time.monotonic() + patience
        while self.jobs.unfinished_tasks and time.monotonic() < end:
            time.sleep(0.05)
        self.stop.set()
        for t in self.threads:
            t.join(2)
        self.listener.close()


def one_client(port, results, index):
    start = time.monotonic()
    deadline = start + CLIENT_DEADLINE
    outcome = "timeout"
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=CLIENT_DEADLINE) as s:
            s.sendall(b"job\n")
            s.settimeout(max(deadline - time.monotonic(), 0.001))
            outcome = s.recv(16).strip().decode().lower() or "closed"
    except socket.timeout:
        pass
    except OSError:
        outcome = "error"
    results[index] = (outcome, time.monotonic() - start)


def run(label, queue_limit):
    server = Server(queue_limit)
    results = [None] * REQUESTS
    threads = []
    for i in range(REQUESTS):
        t = threading.Thread(target=one_client, args=(server.port, results, i))
        t.start()
        threads.append(t)
        time.sleep(SPACING)
    for t in threads:
        t.join()
    server.drain_and_stop()
    counts = {}
    for outcome, _ in results:
        counts[outcome] = counts.get(outcome, 0) + 1
    ok_times = [t for o, t in results if o == "ok"]
    slowest = max(ok_times) if ok_times else 0.0
    ok = counts.get("ok", 0)
    print(f"{label}")
    print(f"   client outcomes: ok={ok} busy={counts.get('busy', 0)} gave up={counts.get('timeout', 0)}")
    print(f"   slowest successful reply: {slowest:.2f} s (client deadline {CLIENT_DEADLINE} s)")
    print(f"   max queue depth seen: {server.max_depth}")
    print(f"   jobs the server executed: {server.executed}  (wasted on gone clients: {server.executed - ok})")


def main():
    capacity = WORKERS / SERVICE_TIME
    offered = 1 / SPACING
    print(f"capacity = {WORKERS} workers / {SERVICE_TIME} s = {capacity:.0f} req/s; offered = {offered:.0f} req/s for {REQUESTS * SPACING:.1f} s")
    run("A. unbounded queue", 0)
    run("B. queue limit 4, reject with BUSY", 4)


if __name__ == "__main__":
    main()
