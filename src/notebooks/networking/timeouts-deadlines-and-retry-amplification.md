---
title: "Timeouts, deadlines, and retry amplification"
subtitle: "A timeout on one call is not a deadline on the whole operation. Bound the total time with a monotonic deadline, pass the remainder downstream, and retry in one place with a budget, or every layer multiplies the load."
description: "Per-recv timeouts versus total monotonic deadlines, EAGAIN and EINTR, deadline propagation, and why retries at every layer multiply attempts, with a loopback slow-drip demo and the arithmetic of 27 and 243 calls."
readingTime: "10 min"
---

A client that says "time out after 5 seconds" has usually only said "give each blocking call 5 seconds". Those are different promises, and the gap is where slow servers, queues and retry storms live. This lesson separates the two, then shows how retries combine across layers. For the general decision of what to do when the outcome is unknown, see [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/); for the controls that limit the damage, see [Rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/) and [Circuit breakers and bulkheads](/system/learn/circuit-breakers-and-bulkheads/).

## Per-call timeouts reset; deadlines do not

TCP gives you a byte stream, so a read can legitimately return a few bytes at a time. If you set `SO_RCVTIMEO` or `settimeout()` to 0.5 s and loop on `recv`, every successful call restarts that clock. A server dripping one byte every 0.1 s never trips it, and the loop runs as long as the server cares to continue. Linux documents the timeout as applying to each blocked call: if some data has already been transferred when the timeout expires, the call returns the amount transferred rather than an error, and only a call with no data fails.[^man-socket]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable timeline comparing a per-recv timeout with a total deadline">
  <a href="/images/notebooks/networking/total-deadline-vs-per-recv.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the timeout versus deadline timeline at full size">
    <img src="/images/notebooks/networking/total-deadline-vs-per-recv.svg" width="900" height="420" loading="lazy" alt="Two timelines of a server sending one byte every 0.1 seconds for 3 seconds. A client with a 0.5 second timeout on every recv call finishes normally after about 3.1 seconds. A client with one 1.0 second monotonic deadline stops after about 9 bytes." />
  </a>
  <figcaption>Figure 1. The same slow server read two ways. Original diagram; times are from the companion demo on loopback.</figcaption>
</figure>

The fix is a **total deadline** computed once from a monotonic clock, with each call given only the time that remains. Use a monotonic clock because wall-clock time can jump when it is adjusted. Pass `min(remaining, per_call_cap)` into every blocking call, and treat `remaining <= 0` as failure before you call again.

## EAGAIN, EINTR and what they mean

- **`EAGAIN` / `EWOULDBLOCK`**: on a non-blocking socket, there is no data now; on a socket with a timeout, the timeout expired with nothing transferred. It means "try later", not "connection broken".[^man-recv]
- **`EINTR`**: a signal handler interrupted a blocked call before data arrived. Linux restarts many slow calls automatically when the handler was installed with `SA_RESTART`, but calls on sockets with a timeout set are never restarted, so they fail with `EINTR`. C code must catch it and loop, using the *remaining* deadline rather than the original timeout.[^man-signal] Python since version 3.5 retries these calls itself and recomputes the timeout, so application code rarely sees `InterruptedError`.[^pep475]
- **A partial result**: `recv` may return fewer bytes than asked, and a timeout after some data returns that data. Always loop until the framing says you are done; [framing and partial I/O](/networking/#production-networking) covers this in detail.

A timeout also does not say whether the remote side did the work. The request may have been executed, partly executed, or never read. That is the unknown-outcome problem, which is why a retry of anything with side effects needs an idempotency key.

## Deadlines across hops

An operation that crosses several services needs one budget, not one timeout per service. gRPC takes this approach: a client sets a deadline, the library sends the remaining time as a timeout header, and a server should stop work when it passes. By default gRPC has *no* deadline, so a call can wait indefinitely unless one is set.[^grpc-deadlines] Google's SRE chapter makes the same point: with no deadline or a very high one, work from a long-resolved problem can keep consuming server resources, while a deadline that is too short makes expensive requests fail consistently, so the value needs deliberate choice.[^sre-cascade] A server that sees little time left should reject at once rather than start work that cannot finish. The absolute deadline stays fixed while the remaining budget shrinks at every hop; a relative timeout on the wire is just that remainder at send time. Child budgets of *sequential* calls add up along the critical path and must fit inside the parent's remainder, together with the parent's own local work, network transit and the time to return the response, which are not free; *parallel* fan-out needs only the slowest child (plus those same overheads) to fit, not the sum.

## Retry amplification

Retries are valuable for transient failures but each one asks the server to spend more work. Amazon calls retries "selfish": they spend server capacity to improve one caller's odds.[^aws-retries] The danger is *layers*. If a request passes through three layers and each makes three attempts, and the bottom layer is failing, the bottom sees 3 × 3 × 3 = 27 calls for one user action. Amazon's example of five layers with three tries each is a 243-fold load increase on the database.[^aws-retries] Google's SRE book gives the same product rule: backend, frontend and browser all retrying three times (four attempts each) yields 4³ = 64 attempts.[^sre-cascade]

<figure class="lesson-figure" tabindex="0" aria-label="Retry amplification across three layers compared with retrying at one layer">
  <a href="/images/notebooks/networking/retry-amplification-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/networking/retry-amplification-trace.svg" width="960" height="540" loading="lazy" alt="Bars for one user action against a failing database: three layers making three attempts each produce 3, 9 and 27 calls, while retrying at one layer produces 3 calls at each layer." />
  </a>
  <figcaption>Figure 2. The same failing database seen by one user action, with retries at every layer and at one layer. Attempt counts follow the product rule above.</figcaption>
</figure>

Practical guards:

1. **Retry at one layer**, usually the one closest to the user that knows whether the operation is safe to repeat.
2. **Limit attempts per request**, and add a **retry budget**: for example Google's per-client rule that only retries up to about 10% of requests are allowed, or a small token bucket.[^sre-overload]
3. **Use randomized exponential backoff** so clients do not retry in lockstep.[^sre-cascade]
4. **Retry only what is safe**: errors that may succeed later, and operations that are idempotent or carry an idempotency key.
5. **Honor the deadline**: never schedule a retry that cannot finish inside the remaining budget.

## What I ran

`deadline_demo.py` starts a loopback server on an OS-chosen port that sends one byte every 0.1 s for 3 s, then shows both read strategies, the two error types, and the arithmetic of layered retries with a counter at the bottom layer. Actual output on macOS, Python 3.14:

```text
1. per-recv timeout 0.5 s against a server dripping 1 byte / 0.1 s for 3 s
   returned normally after 3.1 s with 30 bytes
2. same server, total deadline 1.0 s
   DeadlineExceeded after 1.0 s: gave up after 9 bytes
3. what 'would block' and 'timed out' look like
   non-blocking recv, no data: errno=EAGAIN
   recv with 0.2 s timeout, no data: TimeoutError
4. attempts reaching the bottom layer when every layer retries
   3 layer(s) x 3 attempts each -> 27 calls
   3 layer(s) x 4 attempts each -> 64 calls
   5 layer(s) x 3 attempts each -> 243 calls
   1 layer(s) x 3 attempts each -> 3 calls
```

Parts 1 and 2 use real sockets and are timings on one machine; they illustrate the mechanism, not performance. Part 4 is arithmetic run through nested function calls, not a network measurement.

[Download deadline_demo.py](/examples/networking/deadline_demo.py)

## Failure trace

| Symptom | Likely cause | Check |
| --- | --- | --- |
| Calls "time out" but threads stay busy for minutes | Per-recv timeout reset by a slow trickle | One monotonic deadline for the whole read |
| Database melts after a brief blip | Each layer retries independently | Attempts per layer; retry only at one |
| Retries arrive in synchronized waves | Backoff without jitter | Randomize delays |
| Work continues after the caller left | Deadline not propagated | Pass remaining time; check cancellation |
| Duplicate side effects after retry | Timeout means "unknown", not "failed" | Idempotency key; read back state |

<details class="knowledge-check">
  <summary>A client uses a 2 s timeout on every recv and still hangs for a minute. Why?</summary>
  <p>The timeout covers each call, not the whole read. If the server sends a little data every second or so, each <code>recv</code> succeeds and restarts the clock. Compute one monotonic deadline up front and give each call only the remaining time.</p>
</details>

**Takeaway:** Bound the whole operation with a monotonic deadline, pass the remaining budget downstream, and retry in one layer with a budget and jitter. Per-call timeouts and independent per-layer retries both fail silently by multiplying time or load.

## References

[^man-socket]: Linux man-pages 6.19, [socket(7), SO_RCVTIMEO and SO_SNDTIMEO](https://man7.org/linux/man-pages/man7/socket.7.html), read 2026-10-23.
[^man-recv]: Linux man-pages 6.19, [recv(2), "Return value" and "Errors"](https://man7.org/linux/man-pages/man2/recv.2.html), read 2026-10-23.
[^man-signal]: Linux man-pages 6.19, [signal(7), "Interruption of system calls and library functions by signal handlers"](https://man7.org/linux/man-pages/man7/signal.7.html), read 2026-10-23.
[^pep475]: Python Software Foundation, [PEP 475 Retry system calls failing with EINTR](https://peps.python.org/pep-0475/), Abstract and Proposal, read 2026-10-23.
[^grpc-deadlines]: gRPC authors, [Deadlines](https://grpc.io/docs/guides/deadlines/) (page dated 7 Jul 2025), read 2026-10-23.
[^sre-cascade]: Betsy Beyer et al., *Site Reliability Engineering*, O'Reilly, 2016, [Chapter 22 Addressing Cascading Failures, "Latency and Deadlines" and "Retries"](https://sre.google/sre-book/addressing-cascading-failures/), read 2026-10-23.
[^sre-overload]: Betsy Beyer et al., *Site Reliability Engineering*, O'Reilly, 2016, [Chapter 21 Handling Overload, "Retries"](https://sre.google/sre-book/handling-overload/), read 2026-10-23.
[^aws-retries]: Marc Brooker, [Timeouts, retries, and backoff with jitter](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/), Amazon Builders' Library, 5 Dec 2019, read 2026-10-23.
