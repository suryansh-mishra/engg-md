"""Local drain demo: readiness 503, new work rejected, old work finishes.

Standard library only, loopback only, every wait is bounded. The process
signals itself, so nothing outside this script is touched.
Run: python3 sigterm_drain.py
"""
import http.client
import os
import signal
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

GRACE_SECONDS = 5.0  # stand-in for terminationGracePeriodSeconds

# One lock serializes admission (check draining, then count the request) with
# the drain transition, so no request can slip in after draining begins.
lock = threading.Lock()
draining = False
in_flight = 0
admitted = threading.Event()  # set once the first /work request is counted
release = threading.Event()  # lets the held /work request finish
stop_requested = False  # set by the signal handler, read by the main thread


def on_sigterm(signum, frame) -> None:
    # Keep the handler minimal: set a plain flag, act on it outside the handler.
    global stop_requested
    stop_requested = True


class Handler(BaseHTTPRequestHandler):
    def do_GET(self) -> None:
        global in_flight
        if self.path == "/ready":
            with lock:
                status = 503 if draining else 200
            self.respond(status, b"ready?")
            return
        with lock:
            if draining:
                admit = False
            else:
                in_flight += 1
                admit = True
        if not admit:
            self.respond(503, b"draining")
            return
        try:
            admitted.set()
            release.wait(timeout=GRACE_SECONDS)  # a slow write that must finish
            self.respond(200, b"done")
        finally:
            with lock:
                in_flight -= 1

    def respond(self, status: int, body: bytes) -> None:
        self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args) -> None:
        pass


def get(port: int, path: str) -> tuple[int, bytes]:
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    try:
        conn.request("GET", path)
        response = conn.getresponse()
        return response.status, response.read()
    finally:
        conn.close()


def wait_until(condition, timeout: float) -> bool:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if condition():
            return True
        time.sleep(0.01)
    return condition()


def main() -> int:
    global draining
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    port = server.server_address[1]
    serving = threading.Thread(target=server.serve_forever, daemon=True)
    serving.start()
    signal.signal(signal.SIGTERM, on_sigterm)

    result: dict[str, tuple[int, bytes]] = {}
    old = threading.Thread(target=lambda: result.update(old=get(port, "/work")))
    old.start()
    if not admitted.wait(timeout=GRACE_SECONDS):
        print("first request was never admitted")
        return 1

    os.kill(os.getpid(), signal.SIGTERM)
    if not wait_until(lambda: stop_requested, timeout=2):
        print("SIGTERM was not delivered")
        return 1
    with lock:
        draining = True

    ready = get(port, "/ready")[0]
    new = get(port, "/work")[0]
    print("after SIGTERM, /ready ->", ready)
    print("after SIGTERM, new /work ->", new)

    release.set()
    wait_until(lambda: in_flight == 0, timeout=GRACE_SECONDS)
    old.join(timeout=GRACE_SECONDS)
    with lock:
        abandoned = in_flight
    print("old /work finished:", result.get("old"))
    print("requests abandoned at the deadline:", abandoned)

    server.shutdown()
    server.server_close()
    serving.join(timeout=GRACE_SECONDS)
    ok = (ready, new, result.get("old"), abandoned) == (503, 503, (200, b"done"), 0)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
