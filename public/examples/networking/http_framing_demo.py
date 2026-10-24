"""HTTP/1.1 message framing: an incremental parser, a framing disagreement, and a truncated response on loopback.

Part 1 feeds the same request to a small parser all at once and one byte at a time.
Part 2 shows how two parsers that pick different framing rules disagree about one byte stream.
Part 3 uses real sockets on 127.0.0.1 (ephemeral port) to show a length-delimited response cut short.
Run: python3 http_framing_demo.py

This is an explicitly NONCONFORMING subset of RFC 9112, written to teach framing, not to be used as a parser.
It handles requests only. It does not implement response framing (HEAD, 1xx/204/304, close-delimited bodies),
CONNECT tunnels, obsolete line folding or trailer fields, and it rejects any transfer coding other than a
lone "chunked". The program exits nonzero if a demonstration does not behave as described.
"""

import re
import socket
import sys
import threading

MAX_HEADER_BYTES = 8192
MAX_BODY_BYTES = 1 << 20
MAX_CHUNK_LINE = 32
HEX_SIZE = re.compile(rb"[0-9A-Fa-f]{1,8}")


class FramingError(Exception):
    pass


def parse_one(buf):
    """Parse one request from `buf`. Returns (request, bytes_used) or None if more bytes are needed."""
    end = buf.find(b"\r\n\r\n")
    if end > MAX_HEADER_BYTES or (end < 0 and len(buf) > MAX_HEADER_BYTES):
        raise FramingError("header section too large")  # checked even when the blank line is present
    if end < 0:
        return None
    head = buf[:end].decode("latin-1").split("\r\n")
    request_line = head[0].split(" ")
    if len(request_line) != 3 or not request_line[2].startswith("HTTP/1."):
        raise FramingError("malformed request line")
    method, target, version = request_line
    headers = {}
    for line in head[1:]:
        name, sep, value = line.partition(":")
        if not sep or not name or name != name.strip():
            raise FramingError("malformed header line")
        headers.setdefault(name.lower(), []).append(value.strip())
    pos = end + 4
    te, cl = headers.get("transfer-encoding"), headers.get("content-length")
    if te and cl:
        raise FramingError("both Transfer-Encoding and Content-Length: treat as an error (RFC 9112 6.3)")
    request = {"method": method, "target": target, "body": b""}
    if te:
        if len(te) != 1 or te[0].lower() != "chunked":
            raise FramingError("unsupported transfer coding (this subset accepts only a lone chunked)")
        body = b""
        while True:
            line_end = buf.find(b"\r\n", pos)
            if line_end < 0:
                if len(buf) - pos > MAX_CHUNK_LINE:
                    raise FramingError("chunk size line too long")
                return None
            size_text = buf[pos:line_end].split(b";")[0]
            if not HEX_SIZE.fullmatch(size_text):
                raise FramingError("bad or oversized chunk size")
            size = int(size_text, 16)
            if len(body) + size > MAX_BODY_BYTES:
                raise FramingError("body too large")
            if size == 0:
                if buf[line_end:line_end + 4] == b"\r\n\r\n":
                    trailer_end = line_end
                else:
                    trailer_end = buf.find(b"\r\n\r\n", line_end)
                if trailer_end < 0:
                    if len(buf) - line_end > MAX_HEADER_BYTES:
                        raise FramingError("trailer section too large")
                    return None
                request["body"] = body
                return request, trailer_end + 4
            data_start = line_end + 2
            if len(buf) < data_start + size + 2:
                return None
            if buf[data_start + size:data_start + size + 2] != b"\r\n":
                raise FramingError("chunk data is not followed by CRLF")
            body += buf[data_start:data_start + size]
            pos = data_start + size + 2
    if cl:
        if len(set(cl)) > 1 or not (cl[0].isascii() and cl[0].isdigit()):
            raise FramingError("invalid Content-Length")
        size = int(cl[0])
        if size > MAX_BODY_BYTES:
            raise FramingError("body too large")
        if len(buf) < pos + size:
            return None
        request["body"] = buf[pos:pos + size]
        pos += size
    return request, pos


def parse_stream(chunks):
    buf, out = b"", []
    for piece in chunks:
        buf += piece
        while True:
            result = parse_one(buf)
            if result is None:
                break
            request, used = result
            out.append(request)
            buf = buf[used:]
    return out, len(buf)


def part1():
    message = (b"POST /orders HTTP/1.1\r\nHost: example.test\r\nTransfer-Encoding: chunked\r\n\r\n"
               b"5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"
               b"GET /health HTTP/1.1\r\nHost: example.test\r\n\r\n")
    whole, left1 = parse_stream([message])
    drip, left2 = parse_stream([message[i:i + 1] for i in range(len(message))])
    print("-- part 1: same bytes, two arrival patterns --")
    print("all at once   :", [(r["method"], r["target"], r["body"]) for r in whole], "leftover", left1)
    print("byte by byte  :", [(r["method"], r["target"], r["body"]) for r in drip], "leftover", left2)
    print("identical     :", whole == drip)
    bad_messages = (
        b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\nContent-Length: 4\r\n\r\n0\r\n\r\n",
        b"POST / HTTP/1.1\r\nContent-Length: 12abc\r\n\r\n",
        b"POST / HTTP/1.1\r\nTransfer-Encoding: gzip, chunked\r\n\r\n0\r\n\r\n",
        b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n-5\r\nhello\r\n0\r\n\r\n",
        b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhelloXX0\r\n\r\n",
        b"GET / HTTP/1.1\r\nX: " + b"a" * (MAX_HEADER_BYTES + 10) + b"\r\n\r\n",
    )
    rejected = 0
    for bad in bad_messages:
        try:
            parse_stream([bad])
        except FramingError as exc:
            rejected += 1
            print("rejected      :", exc)
    return whole == drip and rejected == len(bad_messages)


def drop_header(message, name):
    lines = message.split(b"\r\n")
    return b"\r\n".join(line for line in lines if not line.lower().startswith(name))


def part2():
    print("\n-- part 2: two parsers, one message with both Content-Length and Transfer-Encoding --")
    body = b"0\r\n\r\nGET /admin HTTP/1.1\r\nHost: a.test\r\n\r\n"
    message = (b"POST / HTTP/1.1\r\nHost: a.test\r\nContent-Length: %d\r\nTransfer-Encoding: chunked\r\n\r\n"
               % len(body)) + body
    # Each "parser" ignores one header, which is what a lenient implementation effectively does.
    by_length, _ = parse_stream([drop_header(message, b"transfer-encoding")])
    by_chunk, _ = parse_stream([drop_header(message, b"content-length")])
    print(f"parser A (uses Content-Length) sees {len(by_length)} request(s): {[r['method'] + ' ' + r['target'] for r in by_length]}")
    print(f"parser B (uses chunked)        sees {len(by_chunk)} request(s): {[r['method'] + ' ' + r['target'] for r in by_chunk]}")
    print("A proxy and a server that disagree like this is the shape of request smuggling; RFC 9112 6.3 says to treat it as an error.")
    return len(by_length) == 1 and len(by_chunk) == 2


def part3():
    print("\n-- part 3: Content-Length promised 100 bytes, the server closes after 40 --")
    srv = socket.socket()
    srv.bind(("127.0.0.1", 0))
    srv.listen(1)
    srv.settimeout(3)
    port = srv.getsockname()[1]

    def serve():
        conn, _ = srv.accept()
        conn.settimeout(3)
        conn.recv(1000)
        conn.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n" + b"x" * 40)
        conn.close()

    t = threading.Thread(target=serve)
    t.start()
    client = socket.create_connection(("127.0.0.1", port), timeout=3)
    try:
        client.sendall(b"GET / HTTP/1.1\r\nHost: demo\r\n\r\n")
        data = b""
        while True:
            piece = client.recv(4096)
            if not piece:
                break
            data += piece
        head, _, body = data.partition(b"\r\n\r\n")
        declared = int(head.split(b"Content-Length: ")[1].split(b"\r\n")[0])
        print(f"declared {declared}, received {len(body)} bytes before EOF -> incomplete: {len(body) < declared}")
        print("with no Content-Length and no chunking, the same 40 bytes followed by EOF would look complete")
        return len(body) < declared
    finally:
        client.close()
        t.join(5)
        srv.close()


if __name__ == "__main__":
    results = [part1(), part2(), part3()]
    if not all(results):
        print("FAILED: a demonstration did not behave as described")
        sys.exit(1)
