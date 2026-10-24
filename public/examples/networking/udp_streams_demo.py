"""UDP datagram boundaries on loopback, and a model of loss on a shared TCP stream versus separate QUIC streams.

Part 1 uses real sockets, bound only to 127.0.0.1 on ephemeral ports.
Part 2 is a deterministic model, not a protocol implementation.
Run: python3 udp_streams_demo.py
"""

import socket


def udp_boundaries():
    server = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    server.bind(("127.0.0.1", 0))
    server.settimeout(2)
    client = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    client.settimeout(2)
    addr = server.getsockname()
    try:
        for payload in (b"first", b"", b"third message, longer"):
            client.sendto(payload, addr)
        print("sent 3 datagrams: 5 bytes, 0 bytes, 22 bytes")
        # A UDP receive returns exactly one datagram; a too-small buffer drops the rest of it.
        data, _ = server.recvfrom(3)
        print(f"recvfrom(3)  -> {data!r}   (the other 2 bytes of 'first' are discarded)")
        data, _ = server.recvfrom(100)
        print(f"recvfrom(100) -> {data!r}  (empty datagram is a real message, not EOF)")
        data, _ = server.recvfrom(100)
        print(f"recvfrom(100) -> {data!r}")
        try:
            server.recvfrom(100)
        except socket.timeout:
            print("recvfrom(100) -> timeout: nothing queued, and no end-of-stream signal exists")
    finally:
        server.close()
        client.close()


def icmp_refused():
    probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    probe.bind(("127.0.0.1", 0))
    dead_port = probe.getsockname()[1]
    probe.close()  # nothing listens on this port any more
    client = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    client.settimeout(2)
    try:
        client.connect(("127.0.0.1", dead_port))
        client.send(b"anyone there?")  # succeeds: UDP only hands the datagram to the stack
        try:
            client.recv(100)
        except ConnectionRefusedError:
            print("connected UDP socket to a closed port: the later recv raised ConnectionRefusedError")
        except socket.timeout:
            print("connected UDP socket to a closed port: no error reported before the timeout")
    finally:
        client.close()


def blocked_ticks(streams, lost_stream, mode):
    """Each stream has 4 chunks, one per tick; chunk 1 of `lost_stream` arrives 3 ticks late.

    mode 'tcp': one ordered byte stream, so every later chunk waits behind the late one.
    mode 'quic': ordering is per stream, so only `lost_stream` waits.
    Returns {stream: tick when its last chunk could be delivered}.
    """
    arrivals = {(s, c): c for s in range(streams) for c in range(4)}
    arrivals[(lost_stream, 1)] += 3
    order = sorted(arrivals, key=lambda k: (k[1], k[0]))  # sending order on one connection
    done = {}
    if mode == "tcp":
        clock = 0
        for key in order:
            clock = max(clock, arrivals[key])
            done[key[0]] = clock
    else:
        for s in range(streams):
            clock = 0
            for c in range(4):
                clock = max(clock, arrivals[(s, c)])
            done[s] = clock
    return done


def main():
    print("-- UDP on loopback --")
    udp_boundaries()
    icmp_refused()
    print("\n-- model: 3 streams, 4 chunks each, one chunk of stream 0 arrives 3 ticks late --")
    for mode in ("tcp", "quic"):
        done = blocked_ticks(3, 0, mode)
        print(f"{mode:5s} last chunk of streams 0,1,2 deliverable at ticks: {[done[s] for s in range(3)]}")


if __name__ == "__main__":
    main()
