"""DNS deep dive: a TTL cache, two kinds of "no", and cached failures, on real DNS wire format.

A MODEL, not a measurement of any real resolver or the real DNS. An in-process authoritative
"server" builds genuine DNS response messages (header, question, A/SOA records) as bytes, and a small
caching resolver parses them with struct. Time is a fake clock, so nothing sleeps. No sockets, no
files, no network. Addresses come from the documentation range 192.0.2.0/24 (RFC 5737).

Shows:
  1. a cached answer outlives a change at the authority until its TTL runs out;
  2. NXDOMAIN (name missing) and NODATA (name exists, no records of that type) are different
     responses with different cache scope (RFC 2308);
  3. resolution failures (SERVFAIL here) are cached for a bounded time (RFC 9520 requires between
     1 second and 5 minutes; the 1 s start and doubling below are this program's own policy), which
     protects the upstream but delays recovery.
Run: python3 dns.py   (prints OK and exits 0; exits 1 if an expectation fails)
"""
import struct
import sys

NOERROR, SERVFAIL, NXDOMAIN = 0, 2, 3
A, AAAA, MX, SOA = 1, 28, 15, 6
MIN_FAIL_TTL, MAX_FAIL_TTL = 1.0, 300.0  # RFC 9520 bounds: at least 1 s, at most 5 minutes


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def encode_name(name):
    return b"".join(bytes([len(p)]) + p.encode() for p in name.split(".")) + b"\0"


def decode_name(msg, pos):
    labels = []
    while msg[pos]:
        n = msg[pos]
        labels.append(msg[pos + 1:pos + 1 + n].decode())
        pos += 1 + n
    return ".".join(labels), pos + 1


def rr(name, rtype, ttl, rdata):
    return encode_name(name) + struct.pack("!HHIH", rtype, 1, ttl, len(rdata)) + rdata


def message(qname, qtype, rcode, answers=(), authority=()):
    header = struct.pack("!HHHHHH", 0x1234, 0x8400 | rcode, 1, len(answers), len(authority), 0)
    return header + encode_name(qname) + struct.pack("!HH", qtype, 1) + b"".join(answers) + b"".join(authority)


def parse(msg):
    _, flags, _, an, ns, _ = struct.unpack("!HHHHHH", msg[:12])
    _, pos = decode_name(msg, 12)
    pos += 4
    answers, soa_ttl = [], None
    for index in range(an + ns):
        _, pos = decode_name(msg, pos)
        rtype, _, ttl, rdlen = struct.unpack("!HHIH", msg[pos:pos + 10])
        rdata = msg[pos + 10:pos + 10 + rdlen]
        pos += 10 + rdlen
        if index < an and rtype == A:
            answers.append((".".join(str(b) for b in rdata), ttl))
        if index >= an and rtype == SOA:
            soa_ttl = ttl
    return flags & 0xF, answers, soa_ttl


class Authority:
    def __init__(self):
        self.zone = {"www.example.test": {A: ("192.0.2.10", 60)}, "api.example.test": {A: ("192.0.2.20", 60)}}
        self.queries = 0
        self.down = False

    def query(self, name, qtype):
        self.queries += 1
        if self.down:
            return message(name, qtype, SERVFAIL)
        soa = rr("example.test", SOA, 30, encode_name("ns.example.test") * 2 + struct.pack("!IIIII", 1, 3600, 600, 86400, 30))
        records = self.zone.get(name)
        if records is None:
            return message(name, qtype, NXDOMAIN, authority=[soa])
        if qtype not in records:
            return message(name, qtype, NOERROR, authority=[soa])  # NODATA: success, zero answers
        address, ttl = records[qtype]
        return message(name, qtype, NOERROR, answers=[rr(name, qtype, ttl, bytes(int(x) for x in address.split(".")))])


class Resolver:
    def __init__(self, authority):
        self.authority = authority
        self.now = 0.0
        self.cache = {}        # (name, type) -> (expiry, outcome)
        self.nxdomain = {}     # name -> expiry; a missing name is missing for every type
        self.failures = {}     # (name, type) -> (expiry, next_duration)

    def resolve(self, name, qtype):
        hit = self.nxdomain.get(name)
        if hit and hit > self.now:
            return "NXDOMAIN", "cache"
        hit = self.cache.get((name, qtype))
        if hit and hit[0] > self.now:
            return hit[1], "cache"
        failed = self.failures.get((name, qtype))
        if failed and failed[0] > self.now:
            return "SERVFAIL", "failure-cache"
        rcode, answers, soa_ttl = parse(self.authority.query(name, qtype))
        if rcode == SERVFAIL:
            duration = failed[1] if failed else MIN_FAIL_TTL
            self.failures[(name, qtype)] = (self.now + duration, min(duration * 2, MAX_FAIL_TTL))
            return "SERVFAIL", "upstream"
        self.failures.pop((name, qtype), None)
        if rcode == NXDOMAIN:
            self.nxdomain[name] = self.now + soa_ttl
            return "NXDOMAIN", "upstream"
        if not answers:
            self.cache[(name, qtype)] = (self.now + soa_ttl, "NODATA")
            return "NODATA", "upstream"
        outcome = answers[0][0]
        self.cache[(name, qtype)] = (self.now + answers[0][1], outcome)
        return outcome, "upstream"


def expect(label, got, want):
    print(f"  t={label[0]:>6}  {label[1]:<22} -> {got[0]:<12} ({got[1]})")
    if got != want:
        fail(f"{label[1]}: expected {want}, got {got}")


def main():
    auth = Authority()
    r = Resolver(auth)
    www, gone, api = "www.example.test", "nope.example.test", "api.example.test"

    print("1. TTL cache survives a change at the authority")
    expect((0, "A www"), r.resolve(www, A), ("192.0.2.10", "upstream"))
    r.now = 10
    auth.zone[www][A] = ("192.0.2.99", 60)
    r.now = 20
    expect((20, "A www (data changed)"), r.resolve(www, A), ("192.0.2.10", "cache"))
    r.now = 61
    expect((61, "A www (TTL passed)"), r.resolve(www, A), ("192.0.2.99", "upstream"))

    print("2. NODATA and NXDOMAIN are different answers with different cache scope")
    probe = Authority()  # a separate server, so these raw looks do not change the query counts below
    for qname in (www, gone):
        rcode, answers, soa_ttl = parse(probe.query(qname, AAAA))
        print(f"  wire: AAAA {qname} -> rcode={rcode} answers={len(answers)} SOA ttl={soa_ttl}")
    if parse(probe.query(www, AAAA))[0] != NOERROR or parse(probe.query(gone, AAAA))[0] != NXDOMAIN:
        fail("rcodes should be NOERROR for NODATA and NXDOMAIN for a missing name")
    expect((61, "AAAA www"), r.resolve(www, AAAA), ("NODATA", "upstream"))
    expect((61, "AAAA nope"), r.resolve(gone, AAAA), ("NXDOMAIN", "upstream"))
    before = auth.queries
    expect((61, "A nope"), r.resolve(gone, A), ("NXDOMAIN", "cache"))
    expect((61, "MX www"), r.resolve(www, MX), ("NODATA", "upstream"))
    if auth.queries != before + 1:
        fail("NXDOMAIN should have covered every type for nope; MX www needed exactly one query")

    print("3. A failure is cached briefly, then retried with backoff; recovery is not instant")
    auth.down = True
    before = auth.queries
    r.now = 100.0
    expect((100.0, "A api"), r.resolve(api, A), ("SERVFAIL", "upstream"))
    r.now = 100.5
    expect((100.5, "A api"), r.resolve(api, A), ("SERVFAIL", "failure-cache"))
    r.now = 101.0
    expect((101.0, "A api (1 s later)"), r.resolve(api, A), ("SERVFAIL", "upstream"))
    auth.down = False
    r.now = 102.0
    expect((102.0, "A api (fixed)"), r.resolve(api, A), ("SERVFAIL", "failure-cache"))
    r.now = 103.0
    expect((103.0, "A api (cache over)"), r.resolve(api, A), ("192.0.2.20", "upstream"))
    if auth.queries - before != 3:
        fail("expected 3 upstream queries for 5 lookups")
    print("OK")


if __name__ == "__main__":
    main()
