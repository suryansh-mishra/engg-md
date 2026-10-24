"""A tiny DNS responder and caching resolver on 127.0.0.1, with a fake clock.

It demonstrates three things with real UDP and TCP sockets:
  1. a positive answer is reused until its TTL runs out, even after the server's data changed;
  2. an NXDOMAIN is also cached, for the SOA-derived negative TTL (RFC 2308);
  3. a UDP answer that does not fit sets TC, and the resolver retries over TCP.

Only loopback ephemeral ports are used. Run: python3 dns_cache_demo.py
"""

import socket
import struct
import threading

UDP_LIMIT = 512  # classic DNS-over-UDP payload limit (RFC 1035, section 4.2.1)
A, TXT, SOA = 1, 16, 6


def encode_name(name):
    out = b""
    for label in name.rstrip(".").split("."):
        out += bytes([len(label)]) + label.encode()
    return out + b"\x00"


def decode_name(msg, pos):
    labels, jumped, end = [], False, pos
    while True:
        n = msg[pos]
        if n & 0xC0 == 0xC0:
            ptr = ((n & 0x3F) << 8) | msg[pos + 1]
            if not jumped:
                end = pos + 2
            pos, jumped = ptr, True
            continue
        pos += 1
        if n == 0:
            break
        labels.append(msg[pos:pos + n].decode())
        pos += n
    return ".".join(labels), (end if jumped else pos)


def rr(rtype, ttl, rdata):
    return b"\xc0\x0c" + struct.pack("!HHIH", rtype, 1, ttl, len(rdata)) + rdata


def build_response(query, zone, truncate_over):
    qid = struct.unpack("!H", query[:2])[0]
    name, pos = decode_name(query, 12)
    qtype = struct.unpack("!H", query[pos:pos + 2])[0]
    question = encode_name(name) + struct.pack("!HH", qtype, 1)
    answers, authority, rcode = b"", b"", 0
    data = zone.get((name, qtype))
    if data is None:
        rcode = 3  # NXDOMAIN
        soa_ttl = 300
        minimum = 60
        soa = (encode_name("ns.test") + encode_name("host.test")
               + struct.pack("!IIIII", 1, 3600, 600, 86400, minimum))
        authority = rr(SOA, min(soa_ttl, minimum), soa)  # RFC 2308: negative TTL is the smaller of the two
    else:
        ttl, rdata = data
        answers = rr(qtype, ttl, rdata)
    flags = 0x8000 | rcode
    msg = (struct.pack("!HHHHHH", qid, flags, 1, 1 if answers else 0, 1 if authority else 0, 0)
           + question + answers + authority)
    if truncate_over and len(msg) > UDP_LIMIT:
        msg = struct.pack("!HHHHHH", qid, flags | 0x0200, 1, 0, 0, 0) + question
    return msg


class Server:
    def __init__(self, zone):
        self.zone = zone
        self.queries = {"udp": 0, "tcp": 0}
        self.stop = threading.Event()
        for _ in range(20):
            self.tcp = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            self.tcp.bind(("127.0.0.1", 0))
            self.port = self.tcp.getsockname()[1]
            self.udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            try:
                self.udp.bind(("127.0.0.1", self.port))
                break
            except OSError:
                self.tcp.close()
                self.udp.close()
        else:
            raise RuntimeError("no port free for both UDP and TCP")
        self.tcp.listen(4)
        self.tcp.settimeout(0.1)
        self.udp.settimeout(0.1)
        self.threads = [threading.Thread(target=self.serve_udp), threading.Thread(target=self.serve_tcp)]
        for t in self.threads:
            t.start()

    def serve_udp(self):
        while not self.stop.is_set():
            try:
                query, peer = self.udp.recvfrom(2048)
            except socket.timeout:
                continue
            self.queries["udp"] += 1
            self.udp.sendto(build_response(query, self.zone, truncate_over=True), peer)

    def serve_tcp(self):
        while not self.stop.is_set():
            try:
                conn, _ = self.tcp.accept()
            except socket.timeout:
                continue
            with conn:
                conn.settimeout(1.0)
                size = struct.unpack("!H", recv_exact(conn, 2))[0]
                query = recv_exact(conn, size)
                self.queries["tcp"] += 1
                reply = build_response(query, self.zone, truncate_over=False)
                conn.sendall(struct.pack("!H", len(reply)) + reply)

    def close(self):
        self.stop.set()
        for t in self.threads:
            t.join()
        self.tcp.close()
        self.udp.close()


def recv_exact(conn, n):
    buf = b""
    while len(buf) < n:
        chunk = conn.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("EOF before the DNS message was complete")
        buf += chunk
    return buf


def parse_response(msg):
    _, flags, qd, an, ns, _ = struct.unpack("!HHHHHH", msg[:12])
    pos = 12
    for _ in range(qd):
        _, pos = decode_name(msg, pos)
        pos += 4
    records = []
    for _ in range(an + ns):
        _, pos = decode_name(msg, pos)
        rtype, _, ttl, rdlen = struct.unpack("!HHIH", msg[pos:pos + 10])
        records.append((rtype, ttl, msg[pos + 10:pos + 10 + rdlen]))
        pos += 10 + rdlen
    return {"tc": bool(flags & 0x0200), "rcode": flags & 0xF, "an": an, "records": records}


class Resolver:
    def __init__(self, port):
        self.port = port
        self.now = 0.0  # fake clock, seconds
        self.cache = {}  # (name, qtype) -> (expires, result)

    def ask(self, name, qtype):
        query = struct.pack("!HHHHHH", 7, 0x0100, 1, 0, 0, 0) + encode_name(name) + struct.pack("!HH", qtype, 1)
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.settimeout(1.0)
            s.sendto(query, ("127.0.0.1", self.port))
            reply = parse_response(s.recvfrom(4096)[0])
        if reply["tc"]:
            with socket.create_connection(("127.0.0.1", self.port), timeout=1.0) as t:
                t.sendall(struct.pack("!H", len(query)) + query)
                size = struct.unpack("!H", recv_exact(t, 2))[0]
                reply = parse_response(recv_exact(t, size))
            return reply, "udp->tcp"
        return reply, "udp"

    def lookup(self, name, qtype=A):
        key = (name, qtype)
        hit = self.cache.get(key)
        if hit and hit[0] > self.now:
            return hit[1] + " (cache)"
        reply, via = self.ask(name, qtype)
        if reply["rcode"] == 3:
            ttl = min(t for _, t, _ in reply["records"])  # the SOA record's TTL carries the negative TTL
            result = "NXDOMAIN"
        else:
            rtype, ttl, rdata = reply["records"][0]
            result = socket.inet_ntoa(rdata) if rtype == A else f"{len(rdata)}-byte TXT rdata"
        self.cache[key] = (self.now + ttl, result)
        return f"{result} (server via {via}, ttl {ttl})"


def main():
    zone = {("app.test", A): (30, socket.inet_aton("192.0.2.10")),
            ("big.test", TXT): (30, b"".join(bytes([200]) + b"x" * 200 for _ in range(4)))}
    server = Server(zone)
    try:
        r = Resolver(server.port)
        print(f"t=0   app.test        {r.lookup('app.test')}")
        zone[("app.test", A)] = (30, socket.inet_aton("192.0.2.99"))  # operator changes the record
        r.now = 10
        print(f"t=10  app.test        {r.lookup('app.test')}   <- old answer, TTL not over")
        r.now = 31
        print(f"t=31  app.test        {r.lookup('app.test')}")
        r.now = 0
        print(f"t=0   new.test        {r.lookup('new.test')}")
        zone[("new.test", A)] = (30, socket.inet_aton("192.0.2.55"))  # name now exists
        r.now = 20
        print(f"t=20  new.test        {r.lookup('new.test')}   <- negative answer still cached")
        r.now = 61
        print(f"t=61  new.test        {r.lookup('new.test')}")
        r.now = 0
        print(f"t=0   big.test TXT    {r.lookup('big.test', TXT)}")
        print("server saw", server.queries)
    finally:
        server.close()


if __name__ == "__main__":
    main()
