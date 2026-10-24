---
title: "Service calls and RPC"
subtitle: "A call that looks local but crosses a network."
description: "Explain what a remote procedure call hides and what it cannot: variable latency, serialization, deadlines and their propagation, and an unknown outcome when the caller stops waiting."
readingTime: "7 min"
---

In code, `reservations.create(request)` looks like any function call. If `reservations` is a client stub for another service, that line serializes the arguments, sends them over a network, waits, and decodes whatever comes back. The syntax is local. The behavior is not.

## What RPC hides, and what it cannot

An RPC framework generates client and server code from an interface definition, so a caller can invoke a remote method like a function. gRPC, for example, defines services in Protocol Buffers and generates stubs that wrap serialization and the network call.[^grpc-core] That is a convenience, not a guarantee of local semantics.

A remote call differs from an in-process call in ways a stub cannot remove. Latency is far more variable. Arguments must be serialized into bytes, which restricts what can be passed. Different languages may disagree on numeric and other types.[^ddia-rpc] A call can also fail in a way no local call does: the request or reply is lost, or the server is slow, and the caller cannot tell which.[^ddia-tcp]

gRPC even says so in its model: the client and server each decide independently whether the call succeeded, and their conclusions can differ. For instance, the server may finish its response while the client has already passed its deadline.[^grpc-core] Of the call types, a synchronous unary call comes closest to a procedure call, and ordering is guaranteed only within a single RPC, not across different calls.[^grpc-core]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/interfaces/rpc-deadline-unknown.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/interfaces/rpc-deadline-unknown.svg" width="960" height="540" loading="lazy" alt="Sequence diagram: a client calls service A with a 1000 ms deadline, A calls B with about 700 ms remaining, B writes and commits, the reply is lost or late, and the client sees a deadline-exceeded error without knowing the write happened." />
  </a>
  <figcaption>The client's error says it stopped waiting. It does not say whether the write happened.</figcaption>
</figure>

## Deadlines bound waiting

gRPC clients have no deadline by default, so a call can wait indefinitely. The gRPC guidance says clients should always set one.[^grpc-deadlines] Vitillo likewise notes that many libraries default to an infinite timeout and recommends setting one explicitly.[^vitillo-timeout]

A deadline bounds the whole operation, not each step. When service A calls service B on the client's behalf, B should get only the remaining time. Some gRPC implementations propagate the deadline automatically and send it as a remaining timeout, which avoids depending on synchronized clocks; others require you to enable it.[^grpc-deadlines] Without propagation, B may keep working long after the client gave up.

Even when a deadline passes, the server's handler does not stop by itself. The server cancels the RPC, but application code must check for cancellation and stop the work it started, including downstream calls.[^grpc-deadlines] Cancellation is a request to stop. It does not undo a write that already committed.

## An error does not mean "nothing happened"

`DEADLINE_EXCEEDED` means the deadline passed before the call completed. gRPC documents that this can happen even if the operation actually finished on the server.[^grpc-status] Delivery is not execution either: a TCP acknowledgment shows the receiving machine's network stack got the bytes, not that the application processed them.[^ddia-tcp] See the [TCP note](/notebook/tcp/) for what the transport does and does not promise.

This is the [unknown-outcome problem](/system/learn/timeouts-and-unknown-outcomes/) applied to RPC. A client that retries a `CreateReservation` after `DEADLINE_EXCEEDED` may create a second reservation. gRPC says `UNAVAILABLE` is usually retryable with backoff but is not necessarily safe for non-idempotent operations.[^grpc-status] Whether a retry is safe depends on the operation's contract, covered in [errors and retry contracts](/system/learn/errors-and-retry-contracts/).

Practical rules:

- Set a deadline on every call and size it from the caller's remaining budget.
- Pass the remaining time downstream and stop work when the deadline expires.
- Design write methods so a repeat is recognizable, for example with a client-supplied request ID the server remembers.
- Keep calls coarse enough to avoid chatty loops, because each one pays network latency and has its own failure chance.

<details class="knowledge-check">
<summary>A client calls <code>CreateReservation</code> with a 1 second deadline and receives <code>DEADLINE_EXCEEDED</code>. It immediately sends the same call again. What can go wrong, and what should the contract provide?</summary>

The first call may have committed before or after the client gave up, so the retry can create a duplicate reservation. The method needs a way to detect repeats, such as a request ID the server stores with the result, or a status lookup the client can use before deciding to retry.

</details>

## Takeaway

RPC makes a remote call easy to write, not local. Set and propagate deadlines, treat a timeout as an unknown outcome, and give write methods a contract that makes repeats safe.

## References

[^grpc-core]: gRPC Authors, ["Core concepts, architecture and lifecycle"](https://grpc.io/docs/what-is-grpc/core-concepts/). Supports interface definition with Protocol Buffers, stubs wrapping serialization and the network call, independent client and server success decisions, ordering within a single RPC, and synchronous calls as the closest approximation of a procedure call.
[^ddia-rpc]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied second edition, ch. 5 "Encoding and Evolution," "Dataflow Through Services: REST and RPC," printed p. 184; supplied PDF p. 208. Supports that remote calls have variable latency, require serialization of arguments, and may involve differing data types across languages.
[^ddia-tcp]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied second edition, ch. 9 "The Trouble with Distributed Systems," "Unreliable Networks / The Limitations of TCP," printed pp. 348-349; supplied PDF pp. 372-373. Supports that a TCP acknowledgment does not show application processing and that a timeout or broken connection leaves the outcome unknown.
[^grpc-deadlines]: gRPC Authors, ["Deadlines"](https://grpc.io/docs/guides/deadlines/). Supports no default deadline, always setting one, server cancellation with the application needing to stop its own work, and deadline propagation behavior that depends on the implementation.
[^vitillo-timeout]: Roberto Vitillo, Understanding Distributed Systems, ch. 16 "Downstream resiliency," "Timeout," printed pp. 167-169; supplied PDF pp. 169-171. Supports always setting timeouts because many libraries default to an infinite one.
[^grpc-status]: gRPC Authors, ["Status codes and their use in gRPC"](https://grpc.io/docs/guides/status-codes/). Supports that DEADLINE_EXCEEDED can occur even if the operation completed, and that UNAVAILABLE is retryable with backoff but not always safe for non-idempotent operations.
