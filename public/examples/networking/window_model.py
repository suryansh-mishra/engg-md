"""Bandwidth-delay product and window arithmetic, plus an idealized slow-start model.

Pure computation (no sockets). Run: python3 window_model.py
Assumptions: one flow, no loss, no queueing delay, MSS-sized segments, one window per RTT.
"""

MSS = 1448  # bytes of payload per segment (1500 MTU, IPv4, TCP timestamps option)


def bdp_bytes(rate_bits_per_s, rtt_s):
    """Bytes in flight needed to keep a path of this rate and round-trip time full."""
    return rate_bits_per_s * rtt_s / 8


def window_limited_rate(window_bytes, rtt_s):
    """Highest throughput (bits/s) a window can sustain: one window per round trip."""
    return window_bytes * 8 / rtt_s


def slow_start_rounds(target_bytes, init_segments=10):
    """Rounds of doubling from the initial window until cwnd reaches target_bytes."""
    cwnd, rounds, history = init_segments * MSS, 0, []
    while cwnd < target_bytes:
        history.append(cwnd)
        cwnd *= 2
        rounds += 1
    history.append(cwnd)
    return rounds, history


def main():
    rate, rtt = 100e6, 0.040
    bdp = bdp_bytes(rate, rtt)
    print(f"path: {rate / 1e6:.0f} Mbit/s, RTT {rtt * 1000:.0f} ms")
    print(f"BDP = rate x RTT / 8 = {bdp:,.0f} bytes (about {bdp / 1024:.0f} KiB)")

    for label, window in [("64 KiB window (no window scaling)", 65535),
                          ("256 KiB window", 256 * 1024),
                          ("one BDP", bdp)]:
        got = min(window_limited_rate(window, rtt), rate)
        print(f"  {label:34s} -> at most {got / 1e6:6.1f} Mbit/s")

    rounds, history = slow_start_rounds(bdp)
    print(f"slow start from IW10 reaches one BDP after {rounds} round trips "
          f"({rounds * rtt * 1000:.0f} ms), cwnd per round: {[int(h) for h in history]}")

    rtt_lan = 0.0005
    print(f"same rate on a {rtt_lan * 1000:.1f} ms LAN: BDP = {bdp_bytes(rate, rtt_lan):,.0f} bytes")

    print("\nflow control and congestion control both cap the sender:")
    for rwnd, cwnd in [(65535, 14480), (65535, 500000), (4_000_000, 500000)]:
        print(f"  rwnd {rwnd:>9,}  cwnd {cwnd:>9,}  -> may have {min(rwnd, cwnd):>9,} bytes in flight")


if __name__ == "__main__":
    main()
