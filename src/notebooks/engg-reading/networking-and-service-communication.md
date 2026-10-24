---
title: "Networking and service-to-service communication"
subtitle: "A byte acknowledged by a transport is not a request processed by an application, and the retries that mask a flaky network are the same ones that finish off an overloaded service."
description: "How TCP, QUIC, TLS, DNS, HTTP and gRPC carry service calls, what each acknowledgement and timeout does and does not tell you, why deadlines must propagate, and how retries become overload, with a runnable toy model of retry amplification."
readingTime: "12 min"
---

A service call looks like one function call, but it crosses a resolver, a connection, a security handshake, one or more queues, an application, and the same path back. Each layer has its own notion of "done", and most production mistakes come from mixing them up. This study separates them: what **transport** acknowledgement tells you, what **application** outcome you still need, and how deadlines, retries and queues interact when something is slow.

Version note: the specifications are RFC 9293 (TCP), RFC 9000 (QUIC), RFC 9110 (HTTP semantics), RFC 8446 (TLS 1.3) and RFC 2181 (DNS clarifications); the gRPC guides, the AWS Builders' Library article and two Google SRE book chapters were read online. The retry numbers below come from the author's own toy model, not from a measurement of any real system, and the packet-level material is covered in more depth in the Networking notebook's [transport lessons](/networking/#transports).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/domain-network-deadline-retry.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/domain-network-deadline-retry.svg" width="960" height="540" loading="lazy" alt="A client with a one second deadline calls a service, which calls a database with the remaining time; the transport acknowledges bytes before the application commits; a naive retry layer multiplies load while a retry budget caps it."/>
  </a>
  <figcaption>The deadline shrinks as it propagates, a transport acknowledgement arrives before the application's commit, and retries beyond a budget add load to a service that is already slow.</figcaption>
</figure>

## The layers, and what each one promises

| Layer | What it can tell you | What it cannot tell you |
| --- | --- | --- |
| DNS | A name mapped to addresses, cacheable for a TTL | That the address is healthy or that every client has switched |
| TCP | Bytes arrive in order or the connection fails | That the application read, understood or committed them |
| QUIC | Encrypted, multiplexed streams over UDP | That an acknowledged stream frame was consumed |
| TLS | An encrypted channel and, normally, the server's verified identity (a certificate or a pre-shared key); the client is authenticated only if the deployment requires it | That the application operation is safe to repeat |
| HTTP/gRPC | A method, status and deadline convention | Whether a timed-out request ran |

### TCP acknowledgement is not application commit

TCP uses cumulative acknowledgements and retransmits unacknowledged data after a retransmission timeout, and the specification lets the application choose how long to keep trying before declaring the connection failed.[^rfc9293] So a successful `write` only means the local stack accepted the bytes, and an ACK means the peer's **TCP stack** holds them; a `recv` by the server application means it actually read them, which is still not a business commit. They say nothing about whether the server accepted the request, committed it, or crashed a moment later. RFC 9293's sections cover the ACK and timeout mechanics but do not state this application-level point in a quotable sentence; the author derives it from the layering, and QUIC's RFC says the analogous thing outright: a STREAM frame is acknowledged once its data is **enqueued** for the application protocol, which "does not require that data be delivered and consumed".[^rfc9000-ack]

Practical consequence, this study's synthesis: a request can fail from the client's point of view (timeout, reset) after the server has done the work, and can "succeed" at the transport level and never be processed. The only reliable answer to "did it happen" is an application-level result, or a way to ask again safely.

### QUIC and stream independence

QUIC multiplexes several streams in one connection. RFC 9000 says that when a packet is lost, only the streams with data in that packet are blocked waiting for a retransmission, but when one packet carries data from several streams, its loss blocks all of them.[^rfc9000-streams] The practical reading is narrower than the usual slogan. QUIC avoids connection-wide ordered-byte blocking *across* streams, but loss of a packet that carries several streams affects all of them, a single stream is still ordered, and the streams still share the connection's congestion control and flow-control limits, so one stream's burst or a lossy path can slow the others. It does not by itself make an overloaded server respond faster either.

## DNS and TLS: slow-changing assumptions

RFC 2181 states that a DNS TTL is a **maximum**, not a mandatory lifetime, and that implementations may place their own upper bound on it.[^rfc2181] Two consequences follow. Lowering a TTL before a cutover does not guarantee every client switches at that moment, and a caller that resolves once and holds connections open can ignore DNS changes entirely until the connection breaks. Treat DNS as a coarse, eventually consistent hint and design for a drain period.

TLS 1.3 adds a handshake before application data, and a resumed connection can send **0-RTT early data** in its first flight. The RFC says 0-RTT data has weaker replay guarantees than ordinary data because it does not depend on the server's fresh random value, and gives the server mechanisms to limit replay impact.[^rfc8446] So early data should carry only requests that are safe to repeat. Connection reuse is the usual way to avoid paying handshakes repeatedly, which is why [connection pools](/system/learn/connection-pools-and-database-limits/) matter and why their size is itself a capacity limit.

## HTTP semantics and who may retry

RFC 9110 defines **idempotent** methods (including `PUT`, `DELETE` and the safe methods) as those whose repetition has the same *intended* effect, and says they are distinguished because a client can repeat them automatically after a communication failure before it reads a response. It says a client should not automatically retry a non-idempotent request unless it knows the request was not processed or it can ensure it is idempotent.[^rfc9110] A `POST` that creates a payment is the classic case. The standard remedy, which the AWS Builders' Library article also gives, is to make side-effecting APIs idempotent with a request identifier so that a retry is safe.[^aws] See [Errors and retry contracts](/system/learn/errors-and-retry-contracts/) for the design.

## Deadlines, cancellation, and propagation

A **timeout** says how long one hop will wait. A **deadline** is a fixed point in time by which the whole operation must finish; the deadline itself stays the same, while the *remaining budget* shrinks as time passes and the call travels. The gRPC guide says there is no default deadline, so a call can wait indefinitely; when a client's deadline is passed on, it is converted into the remaining timeout at each hop; and when the deadline expires the server side is cancelled, but the application handler has to notice and stop its own work.[^grpc-deadlines] The cancellation guide says the handler must check for cancellation and propagate it to downstream calls.[^grpc-cancel]

If you skip that, a client that gave up after one second still leaves the server and its downstream dependencies grinding on work nobody will read, which keeps the overload alive. Cancellation is cooperative and is not a rollback: work already done stays done, and cancelling alone cannot prevent side effects that happen after the client has left, which is why side effects still need idempotence.

This study's synthesis, a rule of thumb: on a sequential path, the child timeouts plus any retries, backoff and cleanup must fit inside the parent's remaining time; for a parallel fan-out the critical path (the slowest required branch) must fit, not the sum. Each layer should stop doing work when the budget is gone. A retry inside a hop must also fit inside the same deadline; otherwise you get a timeout at the top while the bottom is still on attempt three.

## Retries: useful for transient faults, dangerous for overload

gRPC's retry guide describes a client policy with a maximum number of attempts, exponential backoff with jitter, and a set of retryable status codes, and says there is no retry policy by default. It also describes **transparent retries** for RPCs that never reached the server application, and says that once response headers have been received the RPC is *committed* and is not retried. It describes a retry **throttling** token bucket that pauses retries when tokens fall below half.[^grpc-retry] The AWS article makes the matching argument: retries help with random failures, but they amplify load when the cause is a service that is already overloaded, so a local token bucket limits them, and jitter spreads retries so they do not arrive in synchronised waves.[^aws]

The Google SRE chapter on cascading failures gives a worked example with a backend limited to 10,000 requests per second, and shows how retrying failed requests turns a small excess into a growing one.[^sre-cascading] Its chapter on overload describes client-side **adaptive throttling**, in which a client compares its recent requests with those accepted and begins rejecting locally, and notes that rejecting requests still costs the backend resources, so the point is to shed early.[^sre-overload]

### A toy model

`domain-retry-budget.py` is the author's deterministic toy, not a measurement.[^ex-retry] A server serves 100 requests per tick and clients send 110 new ones per tick; in the first run, every failed request is retried next tick, unbudgeted, up to 10 attempts each; in the second, retries are capped at 10% of new requests.

```text
unbudgeted retries          retries capped at 10% of new
  tick  offered  rejected     tick  offered  rejected
     1      110        10        1      110        10
     5      150        50        3      121        21
    10      200       100       12      121        21
    12      200       100
```

A 10% overload (110 against 100) becomes 200 offered requests against a capacity of 100 once retries accumulate; with the cap, offered load stops at 121. The numbers depend entirely on the model's assumptions, so read the shape, not the values: unbudgeted retries (here up to 10 attempts each) turn a small excess into a large one, and a budget keeps it bounded. A real system also has queues that grow, timeouts that fire, and a server that slows as it saturates, so only measuring your own service will tell you the actual curve. See [Rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/) and [Circuit breakers and bulkheads](/system/learn/circuit-breakers-and-bulkheads/).

## Queueing: where the latency lives

Every hop with a limit (a connection pool, a thread pool, a listen backlog, a proxy buffer) has a queue in front of it, and a queue that is never empty adds waiting time to every request behind it. Under overload a long queue is worse than a refusal: the client may have given up before its turn, and the server then does work for nobody. This is the reason to bound queues, set deadlines that discard stale work, and shed load explicitly, as covered in [Tail latency and saturation](/system/learn/tail-latency-and-saturation/).

## What to inspect

- Per-call: the deadline each hop receives and whether handlers observe cancellation.
- Retries: attempts per request, retry ratio against total traffic, and whether a retry budget exists at the client, not just in a mesh or proxy.
- Connections: pool size, idle reuse, handshake time, and connection resets during deploys.
- DNS: the TTL your resolver or runtime actually honours, and whether long-lived connections ever re-resolve.
- Errors: whether "timed out" is recorded separately from "rejected", because the first is an unknown outcome.

<details class="knowledge-check">
<summary>A client times out a `POST /charge` after 1 second and retries. The first attempt's TCP segments were acknowledged. Was the charge made, and what makes the retry safe?</summary>

Unknown. The transport acknowledgement only shows the bytes reached the server's network stack, not that the application read them, and the server may have finished, still be working, or never have started. A timeout is an unknown outcome, not a failure. The retry is safe only if the operation is idempotent, usually through a request identifier that the server uses to return the earlier result instead of charging again. A deadline and cancellation also matter, but cancellation is cooperative and not a rollback, so the idempotent design is what protects the charge.

</details>

## Reading sequence

1. RFC 9110, [HTTP Semantics](https://www.rfc-editor.org/rfc/rfc9110), the section on idempotent methods.
2. gRPC guides: [Deadlines](https://grpc.io/docs/guides/deadlines/), [Cancellation](https://grpc.io/docs/guides/cancellation/) and [Retry](https://grpc.io/docs/guides/retry/).
3. AWS Builders' Library, [Timeouts, retries, and backoff with jitter](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/).
4. Google SRE book, [Handling Overload](https://sre.google/sre-book/handling-overload/) and [Addressing Cascading Failures](https://sre.google/sre-book/addressing-cascading-failures/).
5. RFC 9000, [QUIC](https://www.rfc-editor.org/rfc/rfc9000), the sections on acknowledgements and streams; RFC 8446, [TLS 1.3](https://www.rfc-editor.org/rfc/rfc8446), the 0-RTT discussion.
6. In the Networking notebook, [transports](/networking/#transports), [application protocols](/networking/#application-protocols) and [production networking](/networking/#production-networking); in this course, [Service calls and RPC](/system/learn/service-calls-and-rpc/) and [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## Take it with you

Every layer's acknowledgement answers its own question. Carry a deadline across hops, make side effects idempotent before you retry them, and cap retries so that a transient fault cannot grow into an outage.

## References

[^rfc9293]: IETF, RFC 9293, "Transmission Control Protocol (TCP)": cumulative acknowledgement, retransmission timeout, and the excessive-retransmission thresholds, with the application able to set the upper one. https://www.rfc-editor.org/rfc/rfc9293 The application-level conclusion is this study's derivation.
[^rfc9000-ack]: IETF, RFC 9000, "QUIC: A UDP-Based Multiplexed and Secure Transport", §13.1: a packet is acknowledged after processing, and for STREAM frames once the data is enqueued, which does not require delivery and consumption. https://www.rfc-editor.org/rfc/rfc9000
[^rfc9000-streams]: IETF, RFC 9000, §13 (introduction to packetization and reliability): loss delays only streams with data in the lost packet, and a packet carrying several streams delays all of them. https://www.rfc-editor.org/rfc/rfc9000 The caution about overload and per-stream ordering is this study's synthesis.
[^rfc2181]: IETF, RFC 2181, "Clarifications to the DNS Specification", §8: the TTL is a maximum, and implementations may cap it. https://www.rfc-editor.org/rfc/rfc2181
[^rfc8446]: IETF, RFC 8446, "The Transport Layer Security (TLS) Protocol Version 1.3", §2.3 on 0-RTT data: weaker replay guarantees and server mitigations. https://www.rfc-editor.org/rfc/rfc8446
[^rfc9110]: IETF, RFC 9110, "HTTP Semantics", §9.2.2 "Idempotent Methods": automatic repetition after a communication failure, and the rule on non-idempotent methods. https://www.rfc-editor.org/rfc/rfc9110
[^aws]: Amazon Builders' Library, "Timeouts, retries, and backoff with jitter" (Dec 5, 2019): retries amplify load, token-bucket limits, jitter, and idempotency for side-effecting APIs. https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/
[^grpc-deadlines]: gRPC documentation, "Deadlines": no default deadline, remaining time on propagation, server cancellation. https://grpc.io/docs/guides/deadlines/
[^grpc-cancel]: gRPC documentation, "Cancellation": handlers must check and propagate cancellation. https://grpc.io/docs/guides/cancellation/
[^grpc-retry]: gRPC documentation, "Retry": policy fields, backoff with jitter, transparent retries, committed RPCs, and the throttling token bucket. https://grpc.io/docs/guides/retry/
[^sre-cascading]: Google, Site Reliability Engineering, "Addressing Cascading Failures": the retry example with a 10,000 queries-per-second limit. https://sre.google/sre-book/addressing-cascading-failures/
[^sre-overload]: Google, Site Reliability Engineering, "Handling Overload": client-side adaptive throttling and the cost of rejected requests. https://sre.google/sre-book/handling-overload/
[^ex-retry]: Author's original toy model, [`domain-retry-budget.py`](/examples/engg-reading/domain-retry-budget.py), run with Python 3 on the author's machine. It is arithmetic under stated assumptions, not a benchmark or a model of any real service.
