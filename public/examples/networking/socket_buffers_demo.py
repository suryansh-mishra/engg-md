"""What the kernel does with bytes on a loopback TCP connection.

Shows, on 127.0.0.1 with ephemeral ports only:
  1. send() succeeds into kernel buffers even though the peer application never calls recv();
  2. a nonblocking send() eventually returns EAGAIN, and partial writes are normal;
  3. data that was received by the peer's kernel is still queued, unread, until the application reads it;
  4. TCP is a byte stream: two sends can be read by one recv, and one send by several recvs;
  5. close() by the sender shows up as EOF (recv returns b"") after the queued bytes.

Buffer sizes and totals are specific to the OS and its settings; do not treat the numbers as constants.
Run: python3 socket_buffers_demo.py
"""

import fcntl
import socket
import struct
import termios
import time

CHUNK = b"x" * 65536
CAP = 256 * 1024 * 1024  # never queue more than this, whatever the OS allows


def unread_bytes(sock):
    """Bytes sitting in the socket's receive queue, not yet read by the application."""
    return struct.unpack("i", fcntl.ioctl(sock, termios.FIONREAD, struct.pack("i", 0)))[0]


def drain(sock):
    total = 0
    while True:
        try:
            data = sock.recv(1 << 20)
        except BlockingIOError:
            return total
        if not data:
            return total
        total += len(data)


def main():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        client = socket.create_connection(listener.getsockname())
        server, _ = listener.accept()
        try:
            print("SO_SNDBUF (client):", client.getsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF))
            print("SO_RCVBUF (server):", server.getsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF))

            client.setblocking(False)
            server.setblocking(False)
            sent, partial_writes = 0, 0
            while sent < CAP:
                try:
                    n = client.send(CHUNK)
                except BlockingIOError:
                    break
                if n < len(CHUNK):
                    partial_writes += 1
                sent += n
            print(f"nonblocking sender stopped with EAGAIN after {sent} bytes "
                  f"({partial_writes} partial write(s)); the server never called recv()")
            time.sleep(0.2)
            print("unread bytes queued in the server's receive buffer:", unread_bytes(server))

            got = drain(server)
            print(f"server then read {got} bytes; sent == read: {sent == got}")
            time.sleep(0.2)
            client.send(b"after-drain")
            time.sleep(0.1)
            print("client can send again after the reader drained:", server.recv(64))

            client.setblocking(True)
            server.setblocking(True)
            client.send(b"hello")
            client.send(b"world")
            time.sleep(0.1)
            first = server.recv(4)
            rest = server.recv(100)
            print(f"two sends, reads of 4 then up to 100 bytes: {first!r} then {rest!r}")

            client.send(b"tail")
            client.close()
            print("after close, reads:", server.recv(100), server.recv(100))
        finally:
            client.close()
            server.close()


if __name__ == "__main__":
    main()
