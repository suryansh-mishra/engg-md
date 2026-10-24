"""Deterministic model of head-of-line blocking for three HTTP streams.

Not a measurement and not a network stack: packets leave one per tick, take one tick to arrive,
and a lost packet is resent six ticks after it was sent. The model only shows who has to wait.
Run: python3 hol_model.py
"""

ONE_WAY = 1
RESEND_AFTER = 6


def arrival_ticks(packets, lost):
    """Return {packet_number: tick at which its data reaches the receiver}."""
    ticks = {}
    for number, _ in enumerate(packets, start=1):
        sent = number
        if number in lost:
            sent += RESEND_AFTER
        ticks[number] = sent + ONE_WAY
    return ticks


def finish_over_tcp(packets, arrivals):
    """TCP hands bytes to the app in order, so a stream waits for every earlier packet."""
    done = {}
    for number, (streams, _) in enumerate(packets, start=1):
        waiting_for = max(arrivals[n] for n in range(1, number + 1))
        for stream in streams:
            done[stream] = max(done.get(stream, 0), waiting_for)
    return done


def finish_over_quic(packets, arrivals, needs):
    """QUIC orders bytes per stream: a stream waits only for packets that carry its own data
    (plus anything its decoder depends on, such as a QPACK table insert)."""
    done = {}
    for number, (streams, _) in enumerate(packets, start=1):
        for stream in streams:
            done[stream] = max(done.get(stream, 0), arrivals[number])
    for stream, packet in needs.items():
        done[stream] = max(done[stream], arrivals[packet])
    return done


def show(title, packets, lost, needs=None):
    arrivals = arrival_ticks(packets, lost)
    tcp = finish_over_tcp(packets, arrivals)
    quic = finish_over_quic(packets, arrivals, needs or {})
    print(title)
    print("  packet contents:", {n: p[1] for n, p in enumerate(packets, start=1)}, "lost:", sorted(lost))
    print("  stream  TCP-finishes  QUIC-finishes")
    for stream in sorted(tcp):
        if stream.startswith("s"):
            print(f"  {stream:<6}  {tcp[stream]:>12}  {quic[stream]:>13}")
    print()


def main():
    # Frames from the three request streams interleaved, one packet each. Packet 1 is lost.
    interleaved = [
        (["s0"], "s0 data"), (["s1"], "s1 data"), (["s2"], "s2 data"),
        (["s0"], "s0 data"), (["s1"], "s1 data"), (["s2"], "s2 data"),
    ]
    show("A. one packet carrying only stream s0 is lost", interleaved, {1})

    # A packet that carries frames from two streams: losing it delays both on QUIC too.
    coalesced = [
        (["s0", "s1"], "s0+s1 data"), (["s2"], "s2 data"), (["s2"], "s2 data"),
        (["s0"], "s0 data"), (["s1"], "s1 data"), (["s2"], "s2 data"),
    ]
    show("B. the lost packet carries frames for s0 and s1", coalesced, {1})

    # Packet 1 holds a header-compression table update; s2's headers refer to that entry.
    with_table = [
        (["enc"], "QPACK table insert"), (["s0"], "s0 data"), (["s1"], "s1 data"),
        (["s2"], "s2 data"), (["s0"], "s0 data"), (["s1"], "s1 data"),
    ]
    show("C. QPACK: s2 references a table insert that was lost", with_table, {1}, needs={"s2": 1})
    print("Case C: s0 and s1 do not reference the insert, so QUIC finishes them early;")
    print("s2 cannot be decoded until the insert arrives, so a dependency can recreate a stall.")


if __name__ == "__main__":
    main()
