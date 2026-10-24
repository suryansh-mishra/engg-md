"""Readiness is not a drain: new connections move, established ones stay.

A model of a connection-level balancer (like a Service virtual IP) over two
loopback backends. Binds only to 127.0.0.1 on OS-chosen ports; all threads and
sockets are closed, and every thread is joined and checked, at the end. The program
exits nonzero if a thread does not finish. Standard library only.
"""

import errno
import socket
import sys
import threading
import time


class Backend:
    def __init__(self, name):
        self.name = name
        self.ready = True
        self.count = 0
        self.conns = []
        self.lock = threading.Lock()
        self.stop_accept = threading.Event()
        self.stop_all = threading.Event()
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(8)
        self.listener.settimeout(0.1)  # a short timeout lets the loop notice the stop flag
        self.port = self.listener.getsockname()[1]
        self.accept_thread = threading.Thread(target=self.accept_loop)
        self.threads = [self.accept_thread]
        self.accept_thread.start()

    def accept_loop(self):
        while not self.stop_accept.is_set():
            try:
                conn, _ = self.listener.accept()
            except TimeoutError:
                continue
            conn.settimeout(0.1)
            with self.lock:
                self.conns.append(conn)
            t = threading.Thread(target=self.serve, args=(conn,))
            with self.lock:
                self.threads.append(t)
            t.start()

    def serve(self, conn):
        try:
            while not self.stop_all.is_set():
                try:
                    data = conn.recv(64)
                except TimeoutError:
                    continue
                if not data:
                    return
                with self.lock:
                    self.count += 1
                    n = self.count
                conn.sendall(f"{self.name}:{n}\n".encode())
        except ConnectionError:
            pass  # the peer or the drain closed this connection: expected here
        finally:
            conn.close()

    def stop_accepting(self):
        """Stop the accept loop, wait for it, then close the listener (new connects are refused)."""
        self.stop_accept.set()
        self.accept_thread.join(2)
        self.listener.close()

    def close_established(self):
        with self.lock:
            conns = list(self.conns)
        for conn in conns:
            try:
                conn.shutdown(socket.SHUT_RDWR)
            except OSError as exc:
                if exc.errno not in (errno.ENOTCONN, errno.EBADF):
                    raise
        self.stop_all.set()

    def join(self):
        """Join every thread and report whether all of them actually finished."""
        self.stop_accept.set()
        self.stop_all.set()
        with self.lock:
            threads = list(self.threads)
        for t in threads:
            t.join(2)
        return not any(t.is_alive() for t in threads)


class Balancer:
    """Picks a backend per new connection, among those marked ready."""

    def __init__(self, backends):
        self.backends = backends
        self.turn = 0

    def connect(self):
        ready = [b for b in self.backends if b.ready]
        backend = ready[self.turn % len(ready)]
        self.turn += 1
        return backend.name, socket.create_connection(("127.0.0.1", backend.port), timeout=1)


def ask(sock):
    """A server close can show up as EOF or, after our send, as a reset: both mean closed."""
    try:
        sock.sendall(b"hi\n")
        data = sock.recv(64)
    except ConnectionError:
        return "closed by server"
    return data.decode().strip() if data else "closed by server"


def main():
    a, b = Backend("A"), Backend("B")
    opened = []
    try:
        run(a, b, opened)
    finally:
        for c in opened:
            c.close()
        a.stop_accept.set()
        b.stop_accept.set()
        joined = a.join() and b.join()
        a.listener.close()
        b.listener.close()
    print(f"5. every server thread joined: {joined}")
    if not joined:
        sys.exit(1)


def run(a, b, opened):
    balancer = Balancer([a, b])

    name, c1 = balancer.connect()
    opened.append(c1)
    print(f"1. long-lived connection c1 landed on {name}; reply: {ask(c1)}")

    a.ready = False
    placed = []
    for _ in range(3):
        n, c = balancer.connect()
        opened.append(c)
        placed.append(n)
    print(f"2. A marked not ready; 3 new connections landed on: {placed}")
    print(f"   c1 on A still works: {ask(c1)}")

    a.stop_accepting()
    try:
        socket.create_connection(("127.0.0.1", a.port), timeout=1).close()
        print("3. direct connect to A after it stopped accepting: succeeded")
    except OSError as exc:
        print(f"3. direct connect to A after it stopped accepting: {type(exc).__name__}")
    print(f"   c1 still works while A drains: {ask(c1)}")

    time.sleep(0.3)
    a.close_established()
    print(f"4. A's drain deadline passed and it closed what remained; c1 now: {ask(c1)}")


if __name__ == "__main__":
    main()
