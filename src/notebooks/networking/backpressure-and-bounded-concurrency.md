---
title: "Backpressure and bounded concurrency"
subtitle: "When work arrives faster than it can be served, something must say no or slow down. Bound the workers and the queue, signal overload early, and let the pressure travel back to the caller instead of piling up in memory."
description: "How backpressure works from TCP windows to application queues: capacity arithmetic, bounded worker pools and queues, early rejection with 503, expired work in queues, and a loopback demo comparing bounded and unbounded queues."
readingTime: "10 min"
---

Every system has a capacity. If arrivals exceed it for long enough, the surplus has to go somewhere: into a buffer, into latency, or back to the sender as a refusal. **Backpressure** is any mechanism that pushes that pressure upstream so the producer slows down or stops. This lesson walks from the layers TCP already provides to the queue you write yourself. For the application patterns, see [Workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/), [Queue lag and backpressure](/system/learn/queue-lag-and-backpressure/), and [Rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/).

## Backpressure you already have

- **TCP receive window.** The receiver advertises how much more data it will accept; a slow reader lets the receive buffer fill and the window shrink, and the sender must stop. TCP lets a receiver keep its window closed indefinitely: the sender sends zero-window probes and the connection stays open as long as the peer keeps acknowledging them.[^rfc9293-window] That means a stalled consumer can hold a sender forever unless the application has its own deadline. The [transports section](/networking/#transports) covers the kernel buffers involved.
- **A full socket send buffer.** A blocking `send` waits; a non-blocking one returns `EAGAIN`. The application sees backpressure as "cannot write now".
- **HTTP/2 flow control.** Credit-based `WINDOW_UPDATE` frames limit DATA per stream and per connection, with an initial window of 65,535 octets, and the limit applies on one hop rather than end to end.[^rfc9113-flow]
- **Router queues.** The book describes a finite FIFO buffer with *tail drop*: when the queue is full, new arrivals are discarded.[^book-fifo] Dropping is the network's blunt form of "no", but it becomes feedback only if the sender reacts to loss or to ECN marks, as TCP congestion control does. A UDP sender that ignores loss is not slowed by the drops at all, which is why RFC 8085 expects such applications to control their own rate.[^rfc8085]

These protect the connection and the path. None of them knows how many requests your *application* can serve, so the application needs its own limit.

## Capacity arithmetic

If a request needs about `S` seconds of a worker and you have `W` workers, the ideal upper bound on sustained capacity is `W / S` requests per second, assuming independent workers and a fixed service time. With 2 workers at 0.05 s each, that is 40 req/s. Real service times vary and workers contend for shared resources, so run below the bound and keep headroom for variance. Arrivals above that rate cannot all be served; they either wait or are refused. A queue only absorbs *bursts*: it helps when the average rate is below capacity and arrivals are uneven. When the average rate exceeds capacity, a bigger queue just converts refusals into delay, because each waiting request adds the time of everything ahead of it. Google's SRE guidance gives an example: a queue ten times the thread count, with 100 ms of work per request, means a full queue adds over a second of waiting, most of it spent queued.[^sre-queue] For steady traffic they suggest keeping the queue short relative to the pool, for example 50% of it or less, so overload shows up as quick rejections.[^sre-queue]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of a bounded queue with early rejection">
  <a href="/images/notebooks/networking/bounded-queue-admission.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the bounded queue diagram at full size">
    <img src="/images/notebooks/networking/bounded-queue-admission.svg" width="900" height="440" loading="lazy" alt="Clients send requests to an admission check. If the four-slot queue is not full the request waits and two workers serve it. If it is full the server replies BUSY immediately and the client can back off. A note says an unbounded queue grew to 44, waits passed the client deadline, and the server did work for clients that had left." />
  </a>
  <figcaption>Figure 1. Admission control: accept into a bounded queue or refuse at once. Original diagram; numbers are from the companion demo.</figcaption>
</figure>

## Designing the limit

1. **Bound concurrency.** Cap workers by the scarcest resource: CPU, database connections, file descriptors, or memory.
2. **Bound the queue.** A small queue plus an immediate "no" gives the caller information while it is still useful. For HTTP, `503 Service Unavailable` means a temporary overload and may carry `Retry-After`; the RFC notes a server may also simply refuse the connection.[^rfc9110-503]
3. **Drop cancelable request work nobody is waiting for, before it has effects.** If a request carries a deadline and has already expired by the time a worker picks it up, running it wastes capacity. This applies to work a caller can abandon, not to durably accepted asynchronous jobs or payment obligations, which must finish or be reconciled even after the client disconnects. The SRE book's example is a request with a 10-second deadline that takes 11 seconds to leave the queue.[^sre-deadlines]
4. **Tell callers not to retry blindly.** A rejection that triggers immediate retries from every client increases load. Google's guidance distinguishes an "overloaded; don't retry" response and client-side throttling so rejected callers back off locally.[^sre-overload] [Retry amplification](/networking/#production-networking) covers retry budgets.
5. **Keep accepting what you can.** The goal is to take as much load as capacity allows, not to shut the door entirely when slightly overloaded.[^sre-overload]

## What I ran

`bounded_queue_demo.py` starts a loopback server with 2 workers (0.05 s of simulated work each) and sends 80 requests at 100 per second, against a client deadline of 0.5 s. It runs once with an unbounded queue and once with a limit of 4 that answers `BUSY`. Actual output on macOS, Python 3.14 (two runs gave the same pattern, with counts differing by one or two):

```text
capacity = 2 workers / 0.05 s = 40 req/s; offered = 100 req/s for 0.8 s
A. unbounded queue
   client outcomes: ok=31 busy=0 gave up=49
   slowest successful reply: 0.48 s (client deadline 0.5 s)
   max queue depth seen: 44
   jobs the server executed: 80  (wasted on gone clients: 49)
B. queue limit 4, reject with BUSY
   client outcomes: ok=40 busy=40 gave up=0
   slowest successful reply: 0.17 s (client deadline 0.5 s)
   max queue depth seen: 4
   jobs the server executed: 40  (wasted on gone clients: 0)
```

The unbounded server did all the work and still delivered fewer useful replies, because late replies went to clients who had left. The bounded server served as many as its capacity allowed, and told the rest immediately. These are timings on a laptop with sleeping threads; they show the shape of the effect, not what a real service will measure.

[Download bounded_queue_demo.py](/examples/networking/bounded_queue_demo.py)

## Failure trace

| Symptom | Likely cause | Check |
| --- | --- | --- |
| Latency climbs steadily, then every request times out | Unbounded queue under sustained overload | Queue depth over time; add a limit |
| CPU busy but few successful responses | Work done for callers who already gave up | Deadline check when dequeuing |
| Retry spike right after rejections | Clients retry immediately | Backoff, retry budget, "don't retry" signal |
| Process runs out of memory under load | Queue or buffer has no cap | Cap every queue, including per-connection buffers |
| Sender stalls although connection looks healthy | Receiver closed its window | Zero window in socket state; application deadlines |

<details class="knowledge-check">
  <summary>Why not just make the queue larger so fewer requests are rejected?</summary>
  <p>If the average arrival rate is above capacity, a larger queue only delays the refusals and adds waiting time for everyone queued. By the time requests reach a worker, callers may have timed out. A queue is for absorbing bursts when average load is below capacity; sustained overload needs rejection or more capacity.</p>
</details>

**Takeaway:** Bound the workers and the queue, refuse early and clearly when full, and skip work whose caller has gone. Backpressure is only useful if it reaches the producer while the answer still matters.

## References

[^rfc9293-window]: IETF, [RFC 9293 Transmission Control Protocol, §3.8.6 Managing the Window and §3.8.6.1 Zero-Window Probing](https://www.rfc-editor.org/rfc/rfc9293#name-managing-the-window), August 2022.
[^rfc8085]: [RFC 8085, UDP Usage Guidelines](https://www.rfc-editor.org/rfc/rfc8085), §3.1 Congestion Control Guidelines.
[^rfc9113-flow]: IETF, [RFC 9113 HTTP/2, §5.2 Flow Control and §5.2.1 Flow-Control Principles](https://www.rfc-editor.org/rfc/rfc9113#name-flow-control), June 2022.
[^rfc9110-503]: IETF, [RFC 9110, §15.6.4 503 Service Unavailable](https://www.rfc-editor.org/rfc/rfc9110#name-503-service-unavailable) and [§10.2.3 Retry-After](https://www.rfc-editor.org/rfc/rfc9110#name-retry-after), June 2022.
[^book-fifo]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§6.2.1 FIFO](https://book.systemsapproach.org/congestion/queuing.html), read 2026-10-23. Project reports CC BY 4.0.
[^sre-queue]: Betsy Beyer et al., *Site Reliability Engineering*, O'Reilly, 2016, [Chapter 22 Addressing Cascading Failures, "Queue Management"](https://sre.google/sre-book/addressing-cascading-failures/), read 2026-10-23.
[^sre-deadlines]: Betsy Beyer et al., *Site Reliability Engineering*, O'Reilly, 2016, [Chapter 22 Addressing Cascading Failures, "Latency and Deadlines"](https://sre.google/sre-book/addressing-cascading-failures/), read 2026-10-23.
[^sre-overload]: Betsy Beyer et al., *Site Reliability Engineering*, O'Reilly, 2016, [Chapter 21 Handling Overload](https://sre.google/sre-book/handling-overload/), including client-side throttling, retries, and load balancing for overloaded backends, read 2026-10-23.
