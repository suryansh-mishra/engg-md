"""Port deep dive: a port number only means something inside a protocol, an address and a network namespace.

Loopback only, ephemeral ports, one process, no files. A 15 s alarm is the total deadline and every
socket has a short timeout. Developed on macOS (Darwin arm64, Python 3.14); POSIX-only because of
signal.alarm. Exact errno values for the "observed, not asserted" lines can differ by OS.
Run: python3 port.py   (prints OK and exits 0; exits 1 if an expectation fails)

1. TCP port N and UDP port N are different endpoints and can coexist.
2. A second TCP bind to the same address and port fails with EADDRINUSE; a wildcard bind overlaps a specific one.
3. Connecting to a port nobody listens on is refused at once.
4. A listener that never calls accept() still lets connect() succeed: "port open" is not "service healthy".
"""
import errno
import signal
import socket
import sys
import time

LOOP = "127.0.0.1"


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def on_alarm(signum, frame):
    fail("total 15 s deadline exceeded")


def listener(backlog=1):
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.bind((LOOP, 0))
    s.listen(backlog)
    return s


def main():
    signal.signal(signal.SIGALRM, on_alarm)
    signal.alarm(15)
    opened = []
    try:
        print("1. The same number in two protocols")
        tcp = listener()
        opened.append(tcp)
        port = tcp.getsockname()[1]
        udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        opened.append(udp)
        udp.bind((LOOP, port))  # raises if the kernel treated the number as shared
        print(f"  TCP listener and UDP socket both bound to 127.0.0.1:{port}")

        print("2. A second owner of the same address and port")
        clash = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        opened.append(clash)
        try:
            clash.bind((LOOP, port))
        except OSError as exc:
            if exc.errno != errno.EADDRINUSE:
                raise
            print(f"  second TCP bind to 127.0.0.1:{port} -> {errno.errorcode[exc.errno]}")
        else:
            fail("a second TCP bind to the same address and port should fail")
        wild = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        opened.append(wild)
        try:
            wild.bind(("0.0.0.0", port))
            print(f"  (observed, not asserted) wildcard bind to 0.0.0.0:{port} succeeded on this OS")
        except OSError as exc:
            if exc.errno != errno.EADDRINUSE:
                raise
            print(f"  (observed, not asserted) wildcard bind to 0.0.0.0:{port} -> {errno.errorcode[exc.errno]}")

        print("3. A port with no listener")
        probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        probe.bind((LOOP, 0))
        dead_port = probe.getsockname()[1]
        probe.close()  # the number was just free; nobody is listening on it now
        refused = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        opened.append(refused)
        refused.settimeout(2)
        started = time.monotonic()
        try:
            refused.connect((LOOP, dead_port))
        except ConnectionRefusedError:
            waited = time.monotonic() - started
            print(f"  connect to 127.0.0.1:{dead_port} -> ConnectionRefusedError after {waited:.3f} s")
            if waited > 1:
                fail("a refusal on loopback should be immediate")
        else:
            fail("connect to an unused port should be refused")

        print("4. A listener that never accepts")
        wedged = listener(backlog=1)
        opened.append(wedged)
        wedged_port = wedged.getsockname()[1]
        client = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        opened.append(client)
        client.settimeout(2)
        client.connect((LOOP, wedged_port))  # completes in the kernel; nothing has called accept()
        client.sendall(b"PING\n")
        print(f"  connect() and send() to 127.0.0.1:{wedged_port} succeeded; local port is {client.getsockname()[1]}")
        client.settimeout(0.3)
        try:
            data = client.recv(16)
        except socket.timeout:
            print("  recv() timed out after 0.3 s: connect succeeded, but no reply arrived")
        else:
            fail(f"nothing should have answered, got {data!r}")
        if client.getsockname()[1] in (port, wedged_port):
            fail("the client should use its own ephemeral port")
    finally:
        for s in opened:
            s.close()
    signal.alarm(0)
    print("OK")


if __name__ == "__main__":
    main()
