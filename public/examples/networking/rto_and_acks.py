"""Two models: the RFC 6298 retransmission timer, and cumulative ACKs versus SACK after one loss.

Pure computation (no sockets). Run: python3 rto_and_acks.py
"""

ALPHA, BETA, K = 1 / 8, 1 / 4, 4


class RtoEstimator:
    """RFC 6298 section 2 and 5: SRTT, RTTVAR, RTO with a 1 s floor and exponential backoff."""

    def __init__(self, granularity=0.001):
        self.srtt = None
        self.rttvar = None
        self.rto = 1.0  # initial RTO before any sample (RFC 6298 rule 2.1)
        self.g = granularity

    def sample(self, rtt):
        if self.srtt is None:
            self.srtt, self.rttvar = rtt, rtt / 2
        else:
            self.rttvar = (1 - BETA) * self.rttvar + BETA * abs(self.srtt - rtt)
            self.srtt = (1 - ALPHA) * self.srtt + ALPHA * rtt
        self.raw = self.srtt + max(self.g, K * self.rttvar)
        self.rto = max(1.0, self.raw)

    def timeout(self):
        self.rto = min(self.rto * 2, 60.0)  # back off; RFC allows a cap of at least 60 s


def ack_trace(lost, total=8, use_sack=False):
    """Receiver view: segments 1..total of one unit each, the segment in `lost` is dropped once.

    SACK output is an abstract block of segment numbers; real SACK blocks are byte ranges.
    """
    received, trace = set(), []
    for seg in range(1, total + 1):
        if seg == lost:
            continue
        received.add(seg)
        nxt = 1
        while nxt in received:
            nxt += 1
        sacked = sorted(s for s in received if s > nxt)
        entry = f"after seg {seg}: ACK {nxt}"
        if use_sack and sacked:
            entry += f"  SACK segs {sacked[0]}-{sacked[-1]}"
        trace.append(entry)
    return trace


def main():
    est = RtoEstimator()
    print("RTO estimator (seconds); samples are measured RTTs")
    for rtt in [0.100, 0.120, 0.090, 0.600, 0.100]:
        est.sample(rtt)
        print(f"  sample {rtt:.3f}  SRTT {est.srtt:.3f}  RTTVAR {est.rttvar:.3f}  "
              f"SRTT+4*RTTVAR {est.raw:.3f}  RTO after 1 s floor {est.rto:.3f}")
    for n in range(1, 4):
        est.timeout()
        print(f"  timer expired x{n}: RTO backs off to {est.rto:.3f}")

    print("\nSegment 3 of 8 is lost; cumulative ACK only")
    for line in ack_trace(lost=3):
        print(" ", line)
    print("The sender sees ACK 3 repeat three times after the original: a fast-retransmit signal (RFC 5681).")
    print("\nSame loss with abstract SACK blocks (segment numbers, not TCP byte ranges)")
    for line in ack_trace(lost=3, use_sack=True):
        print(" ", line)


if __name__ == "__main__":
    main()
