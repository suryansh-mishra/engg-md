"""A tiny pcap reader, checked on synthetic packets, plus a look at our own sockets.

Nothing here captures from a network interface. Part 1 builds packets in memory,
writes them in the classic pcap format, and reads them back. Part 2 starts a
loopback pair on 127.0.0.1 (OS-chosen port) and asks lsof about this process only.
Standard library only; lsof is skipped if it is not installed.
"""

import io
import os
import shutil
import socket
import struct
import subprocess

MTU = 1500
SRC, DST = bytes([10, 0, 0, 1]), bytes([10, 0, 0, 2])  # example addresses


def ones_complement_sum(data):
    if len(data) % 2:
        data += b"\x00"
    total = sum(struct.unpack(f"!{len(data) // 2}H", data))
    while total >> 16:
        total = (total & 0xFFFF) + (total >> 16)
    return total


def checksum(data):
    return (~ones_complement_sum(data)) & 0xFFFF


def tcp_checksum(src, dst, segment):
    pseudo = src + dst + struct.pack("!BBH", 0, 6, len(segment))
    return checksum(pseudo + segment)


def build_frame(seq, ack, flags, payload=b"", tcp_csum="good"):
    tcp = struct.pack("!HHIIBBHHH", 40000, 8080, seq, ack, 5 << 4, flags, 65535, 0, 0) + payload
    if tcp_csum == "good":
        value = tcp_checksum(SRC, DST, tcp)
    else:
        value = 0  # a transmit-offload capture often shows an unfinished checksum
    tcp = tcp[:16] + struct.pack("!H", value) + tcp[18:]
    ip = struct.pack("!BBHHHBBH4s4s", 0x45, 0, 20 + len(tcp), 1, 0, 64, 6, 0, SRC, DST)
    ip = ip[:10] + struct.pack("!H", checksum(ip)) + ip[12:]
    return b"\x02" * 6 + b"\x04" * 6 + b"\x08\x00" + ip + tcp


def write_pcap(frames, snaplen=65535):
    out = io.BytesIO()
    out.write(struct.pack("<IHHiIII", 0xA1B2C3D4, 2, 4, 0, 0, snaplen, 1))
    for i, frame in enumerate(frames):
        kept = frame[:snaplen]
        out.write(struct.pack("<IIII", 1_700_000_000 + i, 0, len(kept), len(frame)))
        out.write(kept)
    return out.getvalue()


def read_pcap(blob):
    magic = struct.unpack("<I", blob[:4])[0]
    if magic != 0xA1B2C3D4:
        raise ValueError("this reader handles only little-endian microsecond files")
    snaplen, linktype = struct.unpack("<II", blob[16:24])
    if linktype != 1:
        raise ValueError("this reader handles only Ethernet link type 1")
    pos, packets = 24, []
    while pos < len(blob):
        _, _, incl, orig = struct.unpack("<IIII", blob[pos:pos + 16])
        packets.append((blob[pos + 16:pos + 16 + incl], orig))
        pos += 16 + incl
    return packets


def explain(frame, orig_len):
    notes = []
    ip = frame[14:]
    ihl = (ip[0] & 0x0F) * 4
    total_len = struct.unpack("!H", ip[2:4])[0]
    if ones_complement_sum(ip[:ihl]) != 0xFFFF:
        notes.append("bad IP header checksum")
    if len(frame) < orig_len:
        notes.append("truncated by snaplen; TCP checksum not checkable")
        return notes, total_len
    seg = ip[ihl:total_len]
    pseudo = ip[12:16] + ip[16:20] + struct.pack("!BBH", 0, 6, len(seg))
    if ones_complement_sum(pseudo + seg) != 0xFFFF:
        notes.append("bad TCP checksum: possibly transmit offload if captured on the sending host")
    if total_len > MTU:
        notes.append(f"IP length {total_len} > MTU {MTU}: possibly GSO/GRO coalescing at the capture point")
    return notes, total_len


def describe(blob):
    names = {0x02: "SYN", 0x12: "SYN,ACK", 0x10: "ACK", 0x18: "PSH,ACK"}
    for i, (frame, orig) in enumerate(read_pcap(blob), 1):
        tcp = frame[34:54]
        seq, ack, _, flags = struct.unpack("!IIBB", tcp[4:14])
        notes, ip_len = explain(frame, orig)
        print(f"   #{i} {names.get(flags, hex(flags)):8} seq={seq} ack={ack} ip_len={ip_len}  {'; '.join(notes) or 'ok'}")


def self_test():
    good = build_frame(1, 1, 0x10, b"hello")
    assert explain(good, len(good))[0] == []
    flipped = good[:-1] + bytes([good[-1] ^ 1])
    assert "bad TCP checksum" in explain(flipped, len(flipped))[0][0]
    pcap = write_pcap([good])
    assert read_pcap(pcap) == [(good, len(good))]
    print("self-test: checksum verify, bit-flip detection and pcap round trip passed")


def part1():
    frames = [
        build_frame(100, 0, 0x02),
        build_frame(900, 101, 0x12),
        build_frame(101, 901, 0x10),
        build_frame(101, 901, 0x18, b"GET / HTTP/1.1\r\n\r\n", tcp_csum="unfinished"),
        build_frame(901, 120, 0x18, b"x" * 2920),
    ]
    print("1. reading a synthetic capture (no live capture)")
    describe(write_pcap(frames))
    print("   same capture with snaplen 54 (headers only):")
    describe(write_pcap(frames[3:4], snaplen=54))


def part2():
    print("2. my own sockets, asked from inside the process")
    if not shutil.which("lsof"):
        print("   lsof not installed; skipped")
        return
    server = socket.socket()
    server.bind(("127.0.0.1", 0))
    server.listen(1)
    port = server.getsockname()[1]
    client = socket.create_connection(("127.0.0.1", port))
    peer, _ = server.accept()
    out = subprocess.run(["lsof", "-nP", "-a", "-p", str(os.getpid()), "-iTCP"], capture_output=True, text=True).stdout
    client_port = client.getsockname()[1]
    for line in out.splitlines()[1:]:
        name = line.split(None, 8)[-1].replace(str(port), "S").replace(str(client_port), "C")
        print(f"   {name}")
    for s in (client, peer, server):
        s.close()


if __name__ == "__main__":
    self_test()
    part1()
    part2()
