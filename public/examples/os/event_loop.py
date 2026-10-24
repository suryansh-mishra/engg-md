"""Nonblocking sockets and a single-threaded event loop.

Demo 1: one thread serves three echo clients that each send 1 MiB over
loopback. Sends are partial, so the loop keeps unsent bytes and asks to be
woken when a socket is writable again. The server stops reading from a
connection whose output backlog is large, which is a small form of
backpressure.

Demo 2: a handler that blocks (time.sleep) stalls every other event,
including a periodic heartbeat. The same work split into short steps does not.

Everything runs on 127.0.0.1 inside one process and is bounded by deadlines.
Standard library only.
"""
import selectors
import socket
import time
import zlib

CLIENTS = 3
PAYLOAD_BYTES = 1 << 20
CHUNK = 64 * 1024
SLOW_CLIENT_CHUNK = 1024
BACKLOG_LIMIT = 64 * 1024
DEADLINE_SECONDS = 20.0


def make_payload(index):
    block = bytes((index * 31 + i) % 251 for i in range(4096))
    return block * (PAYLOAD_BYTES // len(block))


def run_echo():
    sel = selectors.DefaultSelector()
    stats = {"partial_sends": 0, "send_would_block": 0, "read_pauses": 0}
    done = []

    listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    listener.bind(("127.0.0.1", 0))
    listener.listen(CLIENTS)
    listener.setblocking(False)
    port = listener.getsockname()[1]
    sel.register(listener, selectors.EVENT_READ, ("accept", None))

    # Connecting to a loopback listener completes without accept(), so a
    # blocking connect is safe here. Sockets become nonblocking afterwards.
    for index in range(CLIENTS):
        sock = socket.create_connection(("127.0.0.1", port), timeout=5)
        sock.setblocking(False)
        state = {"payload": memoryview(make_payload(index)), "sent": 0,
                 "crc_sent": zlib.crc32(make_payload(index)), "crc_got": 0, "got": 0}
        sel.register(sock, selectors.EVENT_READ | selectors.EVENT_WRITE, ("client", state))

    def send_some(sock, data):
        try:
            n = sock.send(data)
        except BlockingIOError:
            stats["send_would_block"] += 1
            return 0
        if n < len(data):
            stats["partial_sends"] += 1
        return n

    deadline = time.monotonic() + DEADLINE_SECONDS
    while len(done) < CLIENTS:
        if time.monotonic() > deadline:
            raise TimeoutError("event loop did not finish in time")
        for key, mask in sel.select(timeout=1.0):
            kind, state = key.data
            sock = key.fileobj
            if kind == "accept":
                conn, _ = sock.accept()
                conn.setblocking(False)
                sel.register(conn, selectors.EVENT_READ, ("conn", {"out": bytearray(), "eof": False}))
            elif kind == "conn":
                if mask & selectors.EVENT_READ:
                    try:
                        data = sock.recv(CHUNK)
                    except BlockingIOError:
                        data = None
                    if data == b"":
                        state["eof"] = True
                    elif data:
                        state["out"] += data
                if mask & selectors.EVENT_WRITE and state["out"]:
                    n = send_some(sock, state["out"])
                    del state["out"][:n]
                if state["eof"] and not state["out"]:
                    sel.unregister(sock)
                    sock.shutdown(socket.SHUT_WR)
                    sock.close()
                    continue
                events = 0
                if len(state["out"]) > BACKLOG_LIMIT:
                    stats["read_pauses"] += 1
                elif not state["eof"]:
                    events |= selectors.EVENT_READ
                if state["out"]:
                    events |= selectors.EVENT_WRITE
                sel.modify(sock, events, key.data)
            else:
                if mask & selectors.EVENT_WRITE and state["sent"] < PAYLOAD_BYTES:
                    state["sent"] += send_some(sock, state["payload"][state["sent"]:])
                    if state["sent"] == PAYLOAD_BYTES:
                        sock.shutdown(socket.SHUT_WR)
                        sel.modify(sock, selectors.EVENT_READ, key.data)
                if mask & selectors.EVENT_READ:
                    try:
                        data = sock.recv(SLOW_CLIENT_CHUNK)
                    except BlockingIOError:
                        continue
                    if data == b"":
                        sel.unregister(sock)
                        sock.close()
                        ok = state["got"] == PAYLOAD_BYTES and state["crc_got"] == state["crc_sent"]
                        done.append(ok)
                    else:
                        state["got"] += len(data)
                        state["crc_got"] = zlib.crc32(data, state["crc_got"])

    selector_name = type(sel).__name__
    sel.unregister(listener)
    listener.close()
    sel.close()
    print(f"demo 1: {selector_name}; {CLIENTS} clients echoed {PAYLOAD_BYTES} bytes each, "
          f"{'all lengths and checksums match' if all(done) else 'MISMATCH'}")
    print(f"        partial sends seen: {stats['partial_sends'] > 0}; "
          f"server paused reading for backpressure: {stats['read_pauses'] > 0}")
    return all(done)


def heartbeat_gap(blocking_handler):
    """Return the longest gap between 10 ms heartbeats in a 0.5 s run."""
    sel = selectors.DefaultSelector()
    start = time.monotonic()
    next_beat = start + 0.01
    last_beat = start
    max_gap = 0.0
    work_left = 10          # the slow job: 10 slices of 20 ms
    job_due = start + 0.1
    while time.monotonic() - start < 0.5:
        now = time.monotonic()
        if now >= next_beat:
            max_gap = max(max_gap, now - last_beat)
            last_beat = now
            next_beat = now + 0.01
        if work_left and now >= job_due:
            if blocking_handler:
                time.sleep(0.02 * work_left)      # whole job in one handler
                work_left = 0
            else:
                time.sleep(0.02)                  # one slice, then back to the loop
                work_left -= 1
        timeout = max(0.0, min(next_beat, start + 0.5) - time.monotonic())
        sel.select(timeout=timeout)
    sel.close()
    return max_gap


def main():
    ok = run_echo()
    blocked = heartbeat_gap(True)
    sliced = heartbeat_gap(False)
    print(f"demo 2: longest heartbeat gap with one blocking handler {blocked:.2f} s, "
          f"with the job split into slices {sliced:.2f} s")
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
