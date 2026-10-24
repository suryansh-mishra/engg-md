"""TCP close, half-close, reset and refusal on 127.0.0.1, with connection states read from lsof.

lsof is restricted to this process's own sockets (-p PID), so no other traffic is inspected.
A closed connection in TIME_WAIT no longer belongs to a file descriptor, so lsof cannot show it;
pass a number of seconds as the first argument to pause there and look with `netstat -an -f inet`
(macOS) or `ss -tan` (Linux) from another terminal.

Run: python3 tcp_close_demo.py [hold_seconds]
"""

import os
import shutil
import socket
import struct
import subprocess
import sys
import time


def states():
    """Return 'local -> foreign (STATE)' for this process's TCP sockets, listeners excluded."""
    if shutil.which("lsof") is None:
        return ["(lsof not available)"]
    out = subprocess.run(["lsof", "-nP", "-a", "-p", str(os.getpid()), "-iTCP"],
                         capture_output=True, text=True, timeout=10).stdout
    rows = []
    for line in out.splitlines()[1:]:
        name = line.split(None, 8)[-1]
        if "(LISTEN)" not in name:
            rows.append(name.replace("TCP ", ""))
    return sorted(rows)


def show(label):
    print(label)
    for row in states():
        print("   ", row)


def main():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        client = socket.create_connection(listener.getsockname())
        server, _ = listener.accept()
        show("1. established")

        client.sendall(b"request")
        client.shutdown(socket.SHUT_WR)  # half-close: no more data from the client
        print("2. server reads:", server.recv(100), "then", server.recv(100), "(empty = EOF)")
        time.sleep(0.2)
        show("   client has sent FIN; server has not closed")

        server.sendall(b"reply after the client half-closed")
        print("3. client still reads:", client.recv(100))
        server.close()
        print("   client reads after server close:", client.recv(100), "(empty = EOF)")
        time.sleep(0.2)
        show("4. server closed, client is the active closer")
        client.close()
        if len(sys.argv) > 1:
            print("   holding for netstat/ss inspection of the orphaned TIME_WAIT socket")
            time.sleep(float(sys.argv[1]))

        c2 = socket.create_connection(listener.getsockname())
        s2, _ = listener.accept()
        c2.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
        c2.close()  # linger 0: close sends RST instead of FIN
        time.sleep(0.1)
        try:
            s2.recv(100)
        except ConnectionResetError as exc:
            print("5. peer closed with linger 0; server recv raised", type(exc).__name__)
        s2.close()

    probe = socket.socket()
    probe.bind(("127.0.0.1", 0))
    closed_port = probe.getsockname()[1]
    probe.close()  # nothing listens on this port now
    try:
        socket.create_connection(("127.0.0.1", closed_port), timeout=2)
    except ConnectionRefusedError as exc:
        print("6. connect to a port with no listener raised", type(exc).__name__)


if __name__ == "__main__":
    main()
