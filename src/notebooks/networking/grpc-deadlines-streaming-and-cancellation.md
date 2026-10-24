---
title: "gRPC deadlines, streaming, and cancellation"
subtitle: "A gRPC call is an HTTP/2 stream with a status, a deadline and four shapes. Deadlines bound waiting and cancellation stops work, but neither promises that an effect did not happen."
description: "How gRPC runs over HTTP/2, the four call shapes, deadline propagation with relative timeouts, cooperative server-side cancellation, DEADLINE_EXCEEDED ambiguity, retry rules, and why cancellation does not roll back, with a loopback demo."
readingTime: "10 min"
---

gRPC makes a remote call look like a function call, and the network makes that look dangerous. A call can be slow, abandoned, half-finished or completed with nobody left to hear about it. This lesson connects gRPC's deadline and cancellation features to the transport behavior from the earlier lessons, and to the broader [service calls and RPC](/system/learn/service-calls-and-rpc/) and [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) lessons.

## What a call is on the wire

gRPC carries each call on its own HTTP/2 stream. The request headers include the path (`/package.Service/Method`), a content type, and optionally a `grpc-timeout`. Messages travel as length-prefixed frames in DATA, and the result is a `grpc-status` in the trailers, sent even for success.[^grpc-http2] An immediate error can use a "trailers-only" response. A server that sees a non-gRPC content type should answer HTTP 415 so that other HTTP/2 clients do not mistake a gRPC error response (which uses HTTP 200) for success.[^grpc-http2] Because streams share one connection, everything from the [HTTP/2 and HTTP/3 lesson](/networking/#application-protocols) applies: one TCP connection means a loss can stall all in-flight calls, and per-stream and connection flow-control windows limit large streams.

A service definition declares one of four shapes: **unary** (one request, one response), **server streaming**, **client streaming**, or **bidirectional streaming**. Order is preserved within each stream of messages, but the two directions of a bidirectional call run independently.[^grpc-core] The book frames RPC in general as a layer over network limitations and discusses at-most-once semantics, where a server must remember past requests to ignore duplicates, versus idempotent procedures that tolerate repeats.[^book-rpc] gRPC's retry and deduplication story builds on exactly that distinction.

Note that client and server decide independently how the call went. A server may finish and send everything while the client has already given up because the reply arrived after its deadline.[^grpc-core]

## Deadlines

A **deadline** is a point in time after which the client will not wait. APIs differ: some take a deadline, others a timeout (a duration), and a timeout is converted by adding it to the current time. By default gRPC sets no deadline, so a client can wait effectively forever; the guide says to always set a realistic one, preferably starting from known latency and validating with load tests.[^grpc-deadlines] When it expires, the client's call fails with `DEADLINE_EXCEEDED`. The core concepts page defines the deadline in terms of how long a client will wait for the RPC to *complete*, so for the streaming shapes it bounds the whole call, not each message.[^grpc-core] A long-lived stream therefore needs either a deliberately long deadline or an application-level pattern such as periodic re-subscription, plus your own check that messages keep arriving.

The status text matters: the deadline "expired before the operation could complete," and for operations that change state "this error may be returned even if the operation has completed successfully."[^grpc-status] `DEADLINE_EXCEEDED` is therefore an **unknown outcome**, not a "did not happen".

**Propagation.** A service that calls another service should pass the caller's remaining budget on, so no hop spends time on an answer nobody is waiting for. Some implementations propagate automatically (the docs name Java and Go as on by default, C++ as explicit). Because clocks on two machines may disagree, gRPC converts the deadline to a timeout with the already-elapsed time deducted, which avoids relying on synchronized clocks.[^grpc-deadlines] A relative timeout is not a strict guarantee that every remote clock stops at the client's instant, though: transit time and queueing before the server starts counting still consume budget, so a server sees a slightly later effective deadline than the client holds. On the wire the value is `grpc-timeout`: up to eight ASCII digits and a unit (`H`, `M`, `S`, `m`, `u`, `n`); if absent, a server should assume an infinite timeout.[^grpc-http2]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of deadline propagation and cancellation across three hops">
  <a href="/images/notebooks/networking/grpc-deadline-propagation.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the deadline propagation diagram at full size">
    <img src="/images/notebooks/networking/grpc-deadline-propagation.svg" width="900" height="440" loading="lazy" alt="A client with a 1000 millisecond budget calls service A, which calls service B with 800 milliseconds, which calls a store with 450 milliseconds. A timeline shows B committing a write early, the client's deadline expiring, and the cancel reaching B later. A note says cancellation does not roll back the committed write." />
  </a>
  <figcaption>Figure 1. A remaining budget passes down the call chain; cancellation arrives after the write is already committed.</figcaption>
</figure>

## Cancellation is cooperative and best effort

Either side can cancel; deadline expiry and I/O errors trigger cancellation too. On HTTP/2, a client cancel maps to a stream reset, and a broken connection closes calls as `UNAVAILABLE` on the client or `CANCELLED` on the server.[^grpc-http2] When a server is told to stop, its handler may be mid-computation, and the library generally cannot interrupt application code. The handler must check for cancellation periodically and stop, and cancel its own outgoing calls where the language does not do so automatically.[^grpc-cancel] Cancellation also races with the work: a cancel in flight does not stop a handler that is ignoring it, or one that reaches its commit point after the client has already sent the cancel, so effects can still appear after the cancel was sent, not only before it.

The core concepts page says it plainly: "Changes made before a cancellation are not rolled back."[^grpc-core] Cancelling requests that *further* work stop; it is not a transaction abort. If a handler committed a database row at 100 ms and the client cancelled at 1 s, the row stays, and a handler that is slow to notice the cancel may still commit one afterwards.

## Retries

gRPC retries are enabled by default, but there is no default retry policy. Without a policy, only calls that failed from low-level races and that gRPC knows the server never processed are retried; this is "transparent retry". A policy lets gRPC retry more aggressively on listed status codes with exponential backoff and a cap on attempts.[^grpc-retry] Retries add load, which [the retry amplification lesson](/networking/#production-networking) examines, and a retry of a non-idempotent call needs a server that can recognize the repeat. `UNAVAILABLE` is described as a transient condition, but "not always safe to retry non-idempotent operations."[^grpc-status]

## What I ran

`deadline_cancel_demo.py` is a toy RPC on `127.0.0.1` (OS-chosen port), not gRPC. It sends a relative timeout, enforces one total client deadline, and has a server handler that writes a ledger row, then checks for a client disconnect every 50 ms. Actual output on macOS, Python 3.14:

```text
Scenario 1: no deduplication
  first call (0.15 s deadline): DEADLINE_EXCEEDED
  retry with the same key     : OK
  server log                  : ['pay-17: client went away, stopped working', 'pay-17: finished']
  ledger entries              : 2

Scenario 2: server remembers the idempotency key
  first call (0.15 s deadline): DEADLINE_EXCEEDED
  retry with the same key     : OK (duplicate ignored)
  server log                  : ['pay-17: client went away, stopped working']
  ledger entries              : 1
```

The first server handler stopped promptly, yet its ledger row remained. A naive retry then applied the effect again; remembering the key produced one entry. The script also encodes timeouts like `1500m`, `90S` and `100u`, and shows a 5-second clock skew breaking an absolute deadline while the relative timeout stays correct.

[Download deadline_cancel_demo.py](/examples/networking/deadline_cancel_demo.py)

## Failure trace

| Observation | Likely meaning | Action |
| --- | --- | --- |
| Client sees `DEADLINE_EXCEEDED` | Timed out; the server may or may not have acted | Treat as unknown; reconcile before blind retry |
| Server keeps working after client left | Handler ignores cancellation | Check context and cancellation in long loops |
| Many calls fail together as `UNAVAILABLE` | Connection or backend failure | Check connection state, then retry with backoff |
| Downstream service busy long after the user gave up | Deadline not propagated | Pass remaining timeout to every outgoing call |
| Duplicate rows after retry | Non-idempotent handler retried | Add an idempotency key and server-side dedupe |

<details class="knowledge-check">
  <summary>A client cancels a payment RPC at 1 s. Can it assume nothing was charged?</summary>
  <p>No. Cancellation tells the server to stop further work; it does not undo what already happened. If the charge committed before the cancel arrived, it stays, and the same applies to a <code>DEADLINE_EXCEEDED</code> that races a success. The client should query the outcome or retry with an idempotency key so repeats are harmless.</p>
</details>

**Takeaway:** Always set a deadline, propagate the remaining budget, make handlers check for cancellation, and treat `DEADLINE_EXCEEDED` and cancellation as unknown outcomes. Make operations idempotent rather than hoping a cancel rolled them back.

## References

[^grpc-http2]: gRPC authors, [gRPC over HTTP/2 protocol (PROTOCOL-HTTP2.md)](https://github.com/grpc/grpc/blob/master/doc/PROTOCOL-HTTP2.md), grpc/grpc repository default branch, read 2026-10-23.
[^grpc-core]: gRPC authors, [Core concepts, architecture and lifecycle](https://grpc.io/docs/what-is-grpc/core-concepts/) (page last modified 11 May 2026), read 2026-10-23.
[^grpc-deadlines]: gRPC authors, [Deadlines](https://grpc.io/docs/guides/deadlines/) (page last modified 7 July 2025), read 2026-10-23.
[^grpc-cancel]: gRPC authors, [Cancellation](https://grpc.io/docs/guides/cancellation/) (page last modified 29 February 2024), read 2026-10-23.
[^grpc-retry]: gRPC authors, [Retry](https://grpc.io/docs/guides/retry/) (page last modified 26 November 2025), read 2026-10-23.
[^grpc-status]: gRPC authors, [Status codes and their use in gRPC](https://grpc.io/docs/guides/status-codes/) (page last modified 21 August 2024), read 2026-10-23.
[^book-rpc]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.3.1 RPC Fundamentals](https://book.systemsapproach.org/e2e/rpc.html#rpc-fundamentals), "Overcoming Network Limitations", and [§5.3.2 RPC Implementations, gRPC](https://book.systemsapproach.org/e2e/rpc.html#grpc), read 2026-10-23. Project reports CC BY 4.0.
