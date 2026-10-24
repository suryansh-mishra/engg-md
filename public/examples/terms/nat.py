"""NAT deep dive: a toy NAPT translation table, with a fake clock.

This is a MODEL of how a port-translating NAT keeps state. It is not a packet capture, it does not
touch the network, and real devices differ in mapping, filtering, timers and port choice (RFC 4787
and RFC 5382 describe the range of behaviours). No sockets, no files. Runs on Python 3.9+.
Run: python3 nat.py   (prints OK and exits 0; exits 1 if an expectation fails)

1. Two private hosts use the same source port; the NAT gives them different external ports.
2. Replies are translated back only while a mapping exists, and only from the endpoint that was contacted.
3. Endpoint-independent versus address-and-port-dependent mapping: one socket talking to two servers
   gets one external port or two, so an address learned from server A may not work for server B.
4. Idle timeout, keepalive, and a port pool that runs out.
"""
import sys


class Nat:
    def __init__(self, public_ip, ports, idle_timeout, mapping):
        self.public_ip = public_ip
        self.free = list(ports)
        self.idle_timeout = idle_timeout
        self.mapping = mapping  # "eim" or "apdm"
        self.by_key = {}   # key -> external port
        self.entries = {}  # external port -> {"private", "remotes", "last_seen", "key"}

    def _key(self, private, remote):
        return (private, None) if self.mapping == "eim" else (private, remote)

    def _expire(self, now):
        for port, entry in list(self.entries.items()):
            if now - entry["last_seen"] >= self.idle_timeout:
                del self.entries[port]
                del self.by_key[entry["key"]]
                self.free.append(port)

    def outbound(self, private, remote, now):
        """Translate a packet from a private (ip, port) to a remote (ip, port). Returns the external port."""
        self._expire(now)
        key = self._key(private, remote)
        port = self.by_key.get(key)
        if port is None:
            if not self.free:
                return None
            port = self.free.pop(0)
            self.by_key[key] = port
            self.entries[port] = {"private": private, "remotes": set(), "last_seen": now, "key": key}
        entry = self.entries[port]
        entry["remotes"].add(remote)
        entry["last_seen"] = now  # only outbound traffic refreshes the timer in this model
        return port

    def inbound(self, remote, external_port, now):
        """Translate a packet arriving at (public_ip, external_port). Returns the private endpoint or None."""
        self._expire(now)
        entry = self.entries.get(external_port)
        if entry is None or remote not in entry["remotes"]:
            return None  # no mapping, or a sender this host never contacted
        return entry["private"]


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def expect(label, got, want):
    print(f"  {label:<62} -> {got}")
    if got != want:
        fail(f"{label}: expected {want!r}, got {got!r}")


def main():
    server_a, server_b = ("198.51.100.10", 443), ("198.51.100.20", 443)
    laptop, phone = ("192.168.1.10", 5000), ("192.168.1.11", 5000)

    print("1. Same private source port, different external ports")
    nat = Nat("203.0.113.1", range(40000, 40010), idle_timeout=120, mapping="eim")
    p1 = nat.outbound(laptop, server_a, now=0)
    p2 = nat.outbound(phone, server_a, now=0)
    expect("laptop 192.168.1.10:5000 -> A leaves as 203.0.113.1:", p1, 40000)
    expect("phone  192.168.1.11:5000 -> A leaves as 203.0.113.1:", p2, 40001)
    expect("reply from A to :40000 is delivered to", nat.inbound(server_a, 40000, now=1), laptop)
    expect("reply from A to :40001 is delivered to", nat.inbound(server_a, 40001, now=1), phone)

    print("2. No mapping, no delivery")
    expect("unsolicited packet from B to :40000", nat.inbound(server_b, 40000, now=2), None)
    expect("unsolicited packet from A to :40009 (never allocated)", nat.inbound(server_a, 40009, now=2), None)
    expect("same external port, A's source port differs (198.51.100.10:80)", nat.inbound(("198.51.100.10", 80), 40000, now=2), None)

    print("3. Mapping behaviour")
    for mapping in ("eim", "apdm"):
        nat = Nat("203.0.113.1", range(40000, 40010), idle_timeout=120, mapping=mapping)
        via_a = nat.outbound(laptop, server_a, now=0)
        via_b = nat.outbound(laptop, server_b, now=0)
        print(f"  {mapping:<5} laptop:5000 -> A uses :{via_a}; the same socket -> B uses :{via_b}")
        if mapping == "eim":
            expect("eim: B (also contacted) sends to :40000, the port seen by A", nat.inbound(server_b, via_a, now=1), laptop)
            expect("eim: one table entry for the one socket", len(nat.entries), 1)
        else:
            expect("apdm: B (also contacted) sends to :40000, the port seen by A", nat.inbound(server_b, via_a, now=1), None)
            expect("apdm: two entries for the one socket", len(nat.entries), 2)

    print("4. Timers and capacity")
    nat = Nat("203.0.113.1", range(40000, 40003), idle_timeout=120, mapping="eim")
    first = nat.outbound(laptop, server_a, now=0)
    expect("reply at t=119 (inside the idle timeout)", nat.inbound(server_a, first, now=119), laptop)
    expect("reply at t=121 (idle for 121 s, no keepalive)", nat.inbound(server_a, first, now=121), None)
    again = nat.outbound(laptop, server_a, now=130)
    print(f"  the same socket sends again at t=130 and now leaves as :{again} (was :{first})")
    if again == first:
        fail("the model should hand out a different port after expiry")
    nat.outbound(laptop, server_a, now=200)  # keepalive: 70 s after the last outbound packet
    expect("reply at t=300 with a keepalive at t=200", nat.inbound(server_a, again, now=300), laptop)
    nat.outbound(phone, server_a, now=301)
    third = nat.outbound(("192.168.1.12", 5000), server_a, now=301)
    fourth = nat.outbound(("192.168.1.13", 5000), server_a, now=301)
    print(f"  pool of 3 ports, 4 private sockets: allocations {again}, {nat.by_key[(phone, None)]}, {third}, then {fourth}")
    expect("the fourth concurrent private socket gets", fourth, None)
    print("OK")


if __name__ == "__main__":
    main()
