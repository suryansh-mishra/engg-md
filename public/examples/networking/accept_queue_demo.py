"""Accept-queue behaviour on loopback, and ephemeral-port arithmetic.

Binds only 127.0.0.1 on one ephemeral port. Nothing is accepted on purpose,
so the listener's queue fills; every socket is closed before the program ends.
Run: python3 accept_queue_demo.py [backlog]   (default backlog 2)
Results depend on the operating system: this is an observation, not a specification.
"""

import errno
import select
import socket
import sys
import time


def try_connect(addr, wait=0.6):
    """Nonblocking connect; returns (socket, outcome) where outcome is 'connected', 'pending' or an error name."""
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.setblocking(False)
    code = s.connect_ex(addr)
    if code == 0:
        return s, "connected"
    if code not in (errno.EINPROGRESS, errno.EWOULDBLOCK):
        return s, errno.errorcode.get(code, str(code))
    _, writable, _ = select.select([], [s], [], wait)
    if not writable:
        return s, "pending"
    err = s.getsockopt(socket.SOL_SOCKET, socket.SO_ERROR)
    return s, "connected" if err == 0 else errno.errorcode.get(err, str(err))


def queue_experiment(backlog):
    listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    listener.bind(("127.0.0.1", 0))
    listener.listen(backlog)
    addr = listener.getsockname()
    clients = []
    print(f"listen(backlog={backlog}); the program never calls accept()")
    try:
        start = time.monotonic()
        for i in range(1, 8):
            s, outcome = try_connect(addr)
            clients.append(s)
            print(f"  client {i}: {outcome:10s} after {time.monotonic() - start:4.1f}s")
        print("clients that completed the handshake are queued; the others never reached the application")
    finally:
        for s in clients:
            s.close()
        listener.close()


def port_arithmetic(first=32768, last=60999, time_wait=60):
    ports = last - first + 1
    print(f"\nLinux default ip_local_port_range {first}-{last} = {ports:,} ports")
    print(f"for one source IP to one destination IP:port, at most {ports:,} connections can coexist")
    print(f"if every one is closed actively and lingers {time_wait} s: about {ports / time_wait:,.0f} new connections/s sustained")


def main():
    backlog = int(sys.argv[1]) if len(sys.argv) > 1 else 2
    queue_experiment(backlog)
    port_arithmetic()


if __name__ == "__main__":
    main()
