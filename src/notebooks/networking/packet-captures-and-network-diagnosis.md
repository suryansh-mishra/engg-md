---
title: "Packet captures and network diagnosis"
subtitle: "A capture is a record of what one observation point saw, not the truth about the wire. Know where the tap sits, what offload does to packet sizes and checksums, and climb a ladder from cheap questions to expensive ones."
description: "How to read packet captures responsibly: the pcap file format, where a capture point sits relative to GSO, GRO and checksum offload, a diagnostic ladder from DNS to TCP to the application, safe capture etiquette, and a runnable synthetic-capture reader."
readingTime: "10 min"
---

When a network problem is unclear, a packet capture can settle an argument that logs cannot. It can also mislead if you forget that a capture shows one place and one moment. This lesson explains what a capture is, why a capture taken on a host often shows packets that never existed on the wire, and how to diagnose in order of cost. For the TCP mechanics you will be reading, see the [transport section](/networking/#transports) and the [TCP notebook](/notebook/tcp/).

## What a capture file is

The common format is **pcap**: a 24-byte file header, then for each packet a 16-byte record header (timestamp, captured length, original length) followed by the captured bytes. The file header records a *snapshot length*: packets longer than it are cut off, and the two lengths in the record header differ when that happens. The magic number tells a reader the byte order, and one variant records nanosecond timestamps. The header also records the **link-layer type**, which says how to parse each packet's first bytes: Ethernet, loopback, Linux "cooked" capture and others differ, so a parser must check it.[^pcap-savefile] This lesson's reader accepts only little-endian microsecond files with Ethernet framing. Because the headers are separate from the bytes, a tool can check that a packet was truncated and refuse to verify a checksum it cannot compute. A pcap holds what the capture point *observed*, which, as the next section shows, can differ from what a wire carried, and it includes cleartext payload, so treat it like a secret.

## Where the tap sits

A capture on a host sees packets at the host's capture point, which is on the kernel side of the network driver. That matters for two reasons.

- **Checksum offload.** When the NIC computes checksums just before transmit, the capture sees the packet before the checksum is final. Wireshark's documentation says such outgoing packets can show as incorrect, and that Linux and Windows may put only the pseudo-header contribution in the field.[^wireshark-offload] The tcpdump manual says the same: without `--dont-verify-checksums`, outgoing TCP checksums on such interfaces get flagged as bad.[^tcpdump] The checksum itself is a ones'-complement sum over the header, payload, and an IP pseudo-header, so it catches misrouted segments as well as bit errors.[^rfc9293-csum]
- **Segmentation and receive offload.** The kernel's segmentation offloads let the stack handle large buffers and split them into MTU-sized frames later: TSO in the NIC, GSO in software. GRO is the receive-side complement.[^kernel-segoff] A capture before the split or after the merge can show a 2,900-byte packet on a 1,500-byte MTU network, as Wireshark's page notes.[^wireshark-offload] Offload availability and capture position vary by OS, driver and NIC, so you cannot assume what your platform does without checking. This is not a bug and not a path MTU problem; compare it with the [MTU lesson's](/networking/#packet-path) black-hole symptoms, where large packets disappear.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of where a host capture sits on the sending path">
  <a href="/images/notebooks/networking/capture-point-offload.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the capture point diagram at full size">
    <img src="/images/notebooks/networking/capture-point-offload.svg" width="900" height="420" loading="lazy" alt="Sending path from application write through kernel TCP and IP, a capture point on the same host, then the driver or NIC that splits to MTU-size frames and finishes checksums, then the wire. A host capture can show a packet longer than the MTU and an unfinished checksum. A wire observer shows MTU-size frames with valid checksums." />
  </a>
  <figcaption>Figure 1. Where a host capture sits relative to segmentation and checksum offload. Original diagram.</figcaption>
</figure>

## A diagnostic ladder

Climb from cheap and safe to expensive, and stop when you have an answer:

1. **Your own application's view.** Log connect, send, and receive results with sizes, errors and elapsed time. This is usually enough and needs no privileges.
2. **Socket state.** `ss -tn` on Linux or `lsof -nP -iTCP` and `netstat -an` on macOS show the connection states and queues of your own sockets. A pile of `SYN_SENT` or a non-empty `Recv-Q` or `Send-Q` points to a different layer than a pile of `CLOSE_WAIT`. The queue columns depend on state: for an established Linux TCP socket they are byte counts (received-but-unread and written-but-unacknowledged), while for a `LISTEN` socket they are the current accept-queue length and its limit, in connections.[^kernel-diag]
3. **Name and route.** Check what the name resolves to and which route and interface the kernel would pick.
4. **Probe one hop at a time.** Try a TCP connect to the exact address and port, then a TLS handshake, then one request, so you know which step fails.
5. **Capture, last.** Capture only your own test, on a machine you control, with a narrow filter and a short snapshot length.

Commands for step 5 are below. Capturing from a network interface typically needs special privileges (the tcpdump manual points to pcap(3PCAP) for details), and reading a saved file does not.[^tcpdump] Use these only for traffic you generate yourself on a machine you own or are authorized to test. They are **not executed here**:

```text
# Not executed. Capture privilege required; the loopback is commonly "lo" on Linux and "lo0" on macOS.
tcpdump -i lo -n -s 128 -c 50 -w mytest.pcap 'tcp port 8080'
tcpdump -n -r mytest.pcap
```

The quoted text is a capture filter; `tcp port 8080` selects TCP segments with that port as source or destination.[^pcap-filter] `-s 128` keeps only the first 128 bytes of each packet, which includes the headers and limits how much payload you store.

## Reading what you see

| In the capture | It usually means |
| --- | --- |
| SYN repeated, no SYN-ACK | Packets dropped on the way, a filter, or no listener reachable |
| SYN, then immediate RST | Something answered with a reset: often no listener, but also a policy device, a proxy or a full accept queue; check the RST's source and TTL |
| Established, then silence, then retransmissions | Loss or a dead path; the retransmit timer grows between tries |
| Window field of 0 | The receiver's buffer is full; look at the application's read loop |
| ACK present but no application reply | The peer's TCP accepted the bytes; whether the application processed or stored them is unknown, and its reply may have been lost or not yet sent |
| Packet longer than MTU, wrong checksum on outgoing frames | Offload artifacts at the capture point |

## What I ran

`pcap_reader_demo.py` does not capture anything. It builds five synthetic Ethernet, IPv4 and TCP packets in memory with correct checksums, one with an unfinished checksum and one with a 2,960-byte IP length, writes them in pcap format, reads them back, and flags what the reader can verify. A self-test checks the checksum code, bit-flip detection and the file round trip. Part 2 asks `lsof` about this process's own loopback sockets only. Actual output on macOS, Python 3.14:

```text
self-test: checksum verify, bit-flip detection and pcap round trip passed
1. reading a synthetic capture (no live capture)
   #1 SYN      seq=100 ack=0 ip_len=40  ok
   #2 SYN,ACK  seq=900 ack=101 ip_len=40  ok
   #3 ACK      seq=101 ack=901 ip_len=40  ok
   #4 PSH,ACK  seq=101 ack=901 ip_len=58  bad TCP checksum: possibly transmit offload if captured on the sending host
   #5 PSH,ACK  seq=901 ack=120 ip_len=2960  IP length 2960 > MTU 1500: possibly GSO/GRO coalescing at the capture point
   same capture with snaplen 54 (headers only):
   #1 PSH,ACK  seq=101 ack=901 ip_len=58  truncated by snaplen; TCP checksum not checkable
2. my own sockets, asked from inside the process
   127.0.0.1:S (LISTEN)
   127.0.0.1:C->127.0.0.1:S (ESTABLISHED)
   127.0.0.1:S->127.0.0.1:C (ESTABLISHED)
```

The packets are synthetic and addresses are examples (the demo ignores direction), so this validates the reader, not any real network. The reader's heuristics say "possibly" because the same symptoms can have other causes.

[Download pcap_reader_demo.py](/examples/networking/pcap_reader_demo.py)

<details class="knowledge-check">
  <summary>A host capture shows a 2,900-byte TCP packet and bad checksums on outgoing packets. Is the network broken?</summary>
  <p>Not necessarily. On a host with segmentation and checksum offload, the capture point can see a packet before it is split to MTU-size frames and before the NIC fills in the checksum. Check the offload settings and, if it matters, capture from a different point. Real problems show up as retransmissions, resets, or missing replies.</p>
</details>

**Takeaway:** A capture shows what one observation point recorded. Use your application's logs and socket state first, capture only your own traffic with a narrow filter, and read offload artifacts as properties of the capture point rather than faults.

## References

[^pcap-savefile]: The Tcpdump Group, [pcap-savefile(5)](https://www.tcpdump.org/manpages/pcap-savefile.5.html), file header, per-packet header and magic number, read 2026-10-23.
[^kernel-diag]: Linux v6.12, [net/ipv4/tcp_diag.c](https://github.com/torvalds/linux/blob/v6.12/net/ipv4/tcp_diag.c), `tcp_diag_get_info()`: for `TCP_LISTEN` the queues are `sk_ack_backlog` and `sk_max_ack_backlog`; otherwise `rcv_nxt - copied_seq` and `write_seq - snd_una`. This is the inet_diag path; read from source, not executed here.
[^tcpdump]: The Tcpdump Group, [tcpdump(1)](https://www.tcpdump.org/manpages/tcpdump.1.html), options `-r`, `-s`, `-w`, `--dont-verify-checksums` and the note on privileges, read 2026-10-23.
[^pcap-filter]: The Tcpdump Group, [pcap-filter(7)](https://www.tcpdump.org/manpages/pcap-filter.7.html), read 2026-10-23.
[^wireshark-offload]: Wireshark wiki, [CaptureSetup/Offloading](https://wiki.wireshark.org/CaptureSetup/Offloading), "Checksum Offload" and "Segmentation Offload", read 2026-10-23.
[^kernel-segoff]: Linux kernel documentation 7.3.0, [Segmentation Offloads](https://docs.kernel.org/networking/segmentation-offloads.html), TSO, GSO and GRO sections, read 2026-10-23.
[^rfc9293-csum]: IETF, [RFC 9293, §3.1 Header Format, "Checksum"](https://www.rfc-editor.org/rfc/rfc9293#name-header-format), August 2022; IPv4 header checksum in [RFC 791, §3.1 Internet Header Format](https://www.rfc-editor.org/rfc/rfc791), September 1981.
