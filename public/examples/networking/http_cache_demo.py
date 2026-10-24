"""A tiny HTTP cache in front of a loopback origin: freshness, revalidation, Vary, no-store and 302.

The origin is a real stdlib HTTP server on 127.0.0.1 (OS-chosen port). The cache uses a fake clock so no
sleeping is needed. It is a toy, not a conforming or production cache: it caches only GET, assumes it
talks directly to a fresh origin (so it ignores Age, Date and upstream cache headers), keeps the stored
max-age after a 304 instead of merging the 304's header fields, and implements only the rules shown here,
not all of RFC 9111.
Run: python3 http_cache_demo.py
"""

import http.client
import threading
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

STATE = {"version": 1, "hits": Counter(), "conditional": Counter()}


class Origin(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, status, headers, body=b""):
        self.send_response(status)
        for name, value in headers.items():
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = self.path
        STATE["hits"][path] += 1
        if path == "/app.js":
            etag = f'"v{STATE["version"]}"'
            if self.headers.get("If-None-Match") == etag:
                STATE["conditional"][path] += 1
                return self.reply(304, {"ETag": etag, "Cache-Control": "max-age=60"})
            return self.reply(200, {"ETag": etag, "Cache-Control": "max-age=60"}, f"code v{STATE['version']}".encode())
        if path == "/page":
            lang = self.headers.get("Accept-Language", "en")
            return self.reply(200, {"Cache-Control": "max-age=60", "Vary": "Accept-Language"}, f"hello in {lang}".encode())
        if path == "/private-data":
            return self.reply(200, {"Cache-Control": "no-store"}, b"secret")
        if path == "/go":
            return self.reply(302, {"Location": "/app.js"})
        if path == "/go-cached":
            return self.reply(302, {"Location": "/app.js", "Cache-Control": "max-age=60"})
        self.reply(404, {}, b"")


class Cache:
    def __init__(self, port):
        self.port = port
        self.now = 0.0
        self.entries = {}  # path -> list of stored responses

    def fetch(self, path, request_headers=None):
        request_headers = request_headers or {}
        for entry in self.entries.get(path, []):
            if all(request_headers.get(n) == v for n, v in entry["vary"].items()):
                if self.now - entry["stored_at"] < entry["max_age"]:
                    return "HIT", entry["status"], entry["body"]
                if entry["etag"]:
                    request_headers = {**request_headers, "If-None-Match": entry["etag"]}
                    status, headers, body = self.forward(path, request_headers)
                    if status == 304:
                        entry["stored_at"] = self.now
                        return "REVALIDATED", entry["status"], entry["body"]
                    self.entries[path].remove(entry)
                    return "REPLACED", *self.maybe_store(path, request_headers, status, headers, body)
        status, headers, body = self.forward(path, request_headers)
        return "MISS", *self.maybe_store(path, request_headers, status, headers, body)

    def forward(self, path, request_headers):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=2)
        try:
            conn.request("GET", path, headers=request_headers)
            resp = conn.getresponse()
            return resp.status, {k.lower(): v for k, v in resp.getheaders()}, resp.read()
        finally:
            conn.close()

    def maybe_store(self, path, request_headers, status, headers, body):
        control = headers.get("cache-control", "")
        if "no-store" not in control and "max-age=" in control and status != 304:
            vary = {n.strip(): request_headers.get(n.strip()) for n in headers.get("vary", "").split(",") if n.strip()}
            self.entries.setdefault(path, []).append({
                "status": status, "body": body, "etag": headers.get("etag"), "vary": vary,
                "stored_at": self.now, "max_age": int(control.split("max-age=")[1].split(",")[0]),
            })
        return status, body


def run(cache, label, steps):
    before = Counter(STATE["hits"])
    print(label)
    for at, path, headers in steps:
        cache.now = at
        outcome, status, body = cache.fetch(path, headers)
        print(f"  t={at:>5.0f}s {path:<13} {outcome:<11} status={status} body={body.decode()!r}")
    used = {p: STATE["hits"][p] - before[p] for p in STATE["hits"] if STATE["hits"][p] - before[p]}
    print(f"  origin requests: {used}\n")


def main():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Origin)
    thread = threading.Thread(target=server.serve_forever)
    thread.start()
    try:
        cache = Cache(server.server_address[1])
        run(cache, "1. fresh hit, then stale revalidation (304)",
            [(0, "/app.js", None), (10, "/app.js", None), (70, "/app.js", None)])
        STATE["version"] = 2
        run(cache, "2. origin changed: conditional request returns a new 200",
            [(140, "/app.js", None)])
        run(cache, "3. Vary: Accept-Language keeps variants apart",
            [(0, "/page", {"Accept-Language": "en"}), (1, "/page", {"Accept-Language": "fr"}),
             (2, "/page", {"Accept-Language": "en"})])
        run(cache, "4. no-store is never reused",
            [(0, "/private-data", None), (1, "/private-data", None)])
        run(cache, "5. 302 without explicit freshness, then 302 with max-age",
            [(0, "/go", None), (1, "/go", None), (0, "/go-cached", None), (1, "/go-cached", None)])
    finally:
        server.shutdown()
        thread.join()
        server.server_close()


if __name__ == "__main__":
    main()
