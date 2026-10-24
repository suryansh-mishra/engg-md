"""Connection pool deep dive: a small bounded pool over real loopback TCP connections.

Demonstrates (1) a pool cap bounds connections, and a per-request deadline has to cover waiting for
a slot as well as the response, and (2) a reused idle connection can be dead when you pick it up.

Loopback only, ephemeral ports, bounded threads, one total deadline (signal.alarm, 20 s). Everything
it opens it closes. Timing lines are measurements from your machine and vary a little; the checks
are written to hold under that variation. POSIX-only because of signal.alarm. Developed on macOS
(Darwin arm64, Python 3.14); not run on Linux or Windows. It is an illustration, not a production pool.
Run: python3 connection-pool.py   (prints OK and exits 0; exits 1 if an expectation fails)
"""
import collections
import signal
import socket
import sys
import threading
import time

LOOP = "127.0.0.1"


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def on_alarm(signum, frame):
    fail("total 20 s deadline exceeded")


class Server:
    """Line protocol: 'REQ n' -> sleeps service_time, answers 'OK n'. Tracks how many connections are open at once."""

    def __init__(self, service_time, close_after_reply=False):
        self.service_time = service_time
        self.close_after_reply = close_after_reply  # models a server that closes idle/finished connections
        self.lock = threading.Lock()
        self.open_now = 0
        self.max_open = 0
        self.accepted = 0
        self.requests = []
        self.errors = []
        self.sock = socket.socket()
        self.sock.bind((LOOP, 0))
        self.sock.listen(16)
        self.addr = self.sock.getsockname()
        self.threads = []
        self.conns = []
        self.stopping = False
        t = threading.Thread(target=self.accept_loop, daemon=True)
        t.start()
        self.threads.append(t)

    def accept_loop(self):
        while True:
            try:
                conn, _ = self.sock.accept()
            except OSError:
                if self.stopping:
                    return  # listener closed by stop()
                raise
            with self.lock:
                self.accepted += 1
                self.open_now += 1
                self.max_open = max(self.max_open, self.open_now)
                self.conns.append(conn)
            t = threading.Thread(target=self.serve, args=(conn,), daemon=True)
            t.start()
            self.threads.append(t)

    def serve(self, conn):
        conn.settimeout(3)
        buf = b""
        try:
            while True:
                while b"\n" not in buf:
                    chunk = conn.recv(256)
                    if not chunk:
                        return
                    buf += chunk
                line, _, buf = buf.partition(b"\n")
                with self.lock:
                    self.requests.append(line.decode())
                time.sleep(self.service_time)
                conn.sendall(b"OK " + line.split()[1] + b"\n")
                if self.close_after_reply:
                    return
        except (ConnectionResetError, BrokenPipeError):
            pass  # the client gave up (deadline) and closed while we were still working
        except Exception as exc:  # anything else is a bug in this program
            self.errors.append(repr(exc))
        finally:
            conn.close()
            with self.lock:
                self.open_now -= 1

    def stop(self):
        self.stopping = True
        self.sock.close()
        for t in self.threads[1:]:
            t.join(timeout=5)


class AcquireTimeout(Exception):
    pass


class Pool:
    def __init__(self, addr, cap):
        self.addr, self.cap = addr, cap
        self.cond = threading.Condition()
        self.idle = collections.deque()
        self.open = 0
        self.max_open = 0

    def acquire(self, deadline):
        """Returns (connection, reused). Waiting for a slot and connecting both spend the caller's deadline."""
        with self.cond:
            while True:
                if self.idle:
                    return self.idle.pop(), True
                if self.open < self.cap:
                    self.open += 1
                    self.max_open = max(self.max_open, self.open)
                    break
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise AcquireTimeout()
                self.cond.wait(remaining)
        try:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise AcquireTimeout()
            return socket.create_connection(self.addr, timeout=remaining), False
        except BaseException:
            self._free_slot()
            raise

    def release(self, conn):
        with self.cond:
            self.idle.append(conn)
            self.cond.notify()

    def discard(self, conn):
        conn.close()
        self._free_slot()

    def _free_slot(self):
        with self.cond:
            self.open -= 1
            self.cond.notify()

    def close_all(self):
        with self.cond:
            while self.idle:
                self.idle.pop().close()
                self.open -= 1


class Stale(Exception):
    pass


def read_line(conn, deadline):
    buf = b""
    while not buf.endswith(b"\n"):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise socket.timeout()
        conn.settimeout(remaining)
        chunk = conn.recv(64)
        if not chunk:
            return None
        buf += chunk
    return buf.decode().strip()


def attempt(pool, n, deadline, trace=None):
    conn, reused = pool.acquire(deadline)
    if trace is not None:
        trace["got_slot_at"] = time.monotonic()
    try:
        conn.settimeout(max(deadline - time.monotonic(), 0.001))
        conn.sendall(f"REQ {n}\n".encode())
        reply = read_line(conn, deadline)
        if reply is None:
            raise Stale()
    except socket.timeout:
        pool.discard(conn)  # a reply may still be on its way: this connection cannot be reused
        raise
    except (Stale, ConnectionResetError, BrokenPipeError) as exc:
        pool.discard(conn)
        if not reused:
            raise  # a brand-new connection failing is not staleness
        raise Stale() from exc
    except BaseException:
        pool.discard(conn)
        raise
    pool.release(conn)
    return reply, reused


def scenario_deadline():
    print("1. cap 2, six simultaneous requests, 0.2 s service time, 0.5 s deadline each")
    server = Server(service_time=0.2)
    pool = Pool(server.addr, cap=2)
    results, lock = {}, threading.Lock()
    start = time.monotonic()

    def worker(n):
        begun = time.monotonic()
        deadline = begun + 0.5
        trace = {}
        try:
            reply, _ = attempt(pool, n, deadline, trace)
            outcome = "ok" if reply == f"OK {n}" else "wrong reply " + reply
        except AcquireTimeout:
            outcome = "expired waiting for a connection"
        except socket.timeout:
            outcome = "expired waiting for the response"
        waited = trace.get("got_slot_at", time.monotonic()) - begun
        with lock:
            results[n] = (outcome, time.monotonic() - start, waited)

    threads = [threading.Thread(target=worker, args=(n,)) for n in range(6)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(timeout=5)
        if t.is_alive():
            fail("a worker did not finish")
    pool.close_all()
    time.sleep(0.4)  # let the server notice closed connections
    server.stop()
    for n in sorted(results, key=lambda k: results[k][1]):
        outcome, finished, waited = results[n]
        print(f"  request {n}: {outcome:<36} finished {finished:.1f} s, got a connection after {waited:.1f} s")
    outcomes = [r[0] for r in results.values()]
    ok = outcomes.count("ok")
    expired = sum(o.startswith("expired") for o in outcomes)
    print(f"  ok={ok} expired={expired}; pool opened at most {pool.max_open} connections; "
          f"the server saw at most {server.max_open} open at once ({server.accepted} accepted)")
    if server.errors:
        fail("server errors: " + "; ".join(server.errors))
    if ok + expired != 6 or any(o.startswith("wrong") for o in outcomes):
        fail("every request should either succeed or expire")
    if ok < 2 or expired < 1:
        fail("expected some requests to succeed and some to run out of time")
    if pool.max_open > 2 or server.max_open > 2:
        fail("the cap of 2 was exceeded")


def scenario_stale():
    print("2. A reused idle connection that the server already closed")
    server = Server(service_time=0.0, close_after_reply=True)
    pool = Pool(server.addr, cap=1)
    deadline = time.monotonic() + 3
    reply, reused = attempt(pool, 1, deadline)
    print(f"  request 1 on a fresh connection: {reply} (reused={reused}); connection returned to the idle list")
    if reply != "OK 1" or reused:
        fail("first request should succeed on a new connection")
    time.sleep(0.2)  # the server has closed its end; the FIN is waiting in our kernel
    try:
        attempt(pool, 2, deadline)
    except Stale:
        print("  request 2 on the reused connection: the write was accepted locally, the read found a closed connection")
    else:
        fail("the reused connection should have been dead")
    if pool.open != 0:
        fail("a stale connection must leave the pool")
    reply, reused = attempt(pool, 2, deadline)
    print(f"  retry of request 2 (safe only because it is idempotent): {reply} (reused={reused})")
    if reply != "OK 2" or reused:
        fail("the retry should succeed on a new connection")
    pool.close_all()
    server.stop()
    if server.errors:
        fail("server errors: " + "; ".join(server.errors))
    print(f"  the server logged {server.requests}; request 2 appears once because the dead connection never delivered it")
    if server.requests != ["REQ 1", "REQ 2"]:
        fail("unexpected server log " + repr(server.requests))


def main():
    signal.signal(signal.SIGALRM, on_alarm)
    signal.alarm(20)
    scenario_deadline()
    scenario_stale()
    signal.alarm(0)
    print("OK")


if __name__ == "__main__":
    main()
