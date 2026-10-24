---
title: "Proxies, load balancers, and connection pools"
subtitle: "A proxy splits one connection path into two, and each leg has its own limits and failure modes. Readiness decides where new requests go; it does not drain connections that are already open."
description: "How HTTP intermediaries create separate connection legs, what connection-level and request-level balancing do to load, how client connection pools bound concurrency and go stale, and why a Kubernetes readiness change is not a hard drain."
readingTime: "10 min"
---

Put a proxy in front of a service and the path usually stops being one connection: the client talks to the proxy, and the proxy talks to a backend. Each leg then has its own timeouts, limits and ways to fail, and most surprises in production come from assuming one leg's behavior holds for the other. Not every load balancer is such a proxy; the next section separates the kinds. This lesson covers that structure, how pools behave, and what "take this instance out of rotation" really does. For the operational view, see [load balancing and health checks](/system/learn/load-balancing-and-health-checks/) and [connection pools and database limits](/system/learn/connection-pools-and-database-limits/).

## Intermediaries make several connections

RFC 9110 describes three common intermediaries: **proxy**, **gateway** and **tunnel**, and says a message that travels a chain of three intermediaries passes through four separate connections.[^rfc9110-inter] Some HTTP options apply to only the nearest neighbor, some to the endpoints, some to every hop. The `Connection` header is the hop-by-hop mechanism: an intermediary must parse it and remove the named fields and the header itself before forwarding.[^rfc9110-conn] Persistence is likewise per connection. HTTP/1.1 connections persist by default unless a `close` option is present, and a recipient decides based on the most recent message.[^rfc9112-persist] The book notes the cost of persistence: neither side knows how long to keep a connection open, and idle ones consume server resources.[^book-http]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of a proxy with a client leg and a pooled backend leg">
  <a href="/images/notebooks/networking/proxy-two-legs.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the proxy legs diagram at full size">
    <img src="/images/notebooks/networking/proxy-two-legs.svg" width="900" height="440" loading="lazy" alt="Three clients connect to a terminating proxy (a TCP proxy or L7 balancer), which chooses a backend per connection or per request and keeps a capped pool of upstream connections to three backends. Backends A and B are ready; backend C is draining. A note says packet-forwarding L4 balancers can keep one end-to-end connection, each leg of a terminating proxy has its own timeouts and limits, and already-open connections stay open until one side closes them." />
  </a>
  <figcaption>Figure 1. A terminating proxy (TCP or L7) creates a client leg and a pooled backend leg, each with separate timeouts and failure modes.</figcaption>
</figure>

## What the balancer chooses

A **layer 4** balancer picks a backend per TCP connection and does not understand requests. How it forwards varies. A *packet-forwarding* balancer (NAT or direct server return) rewrites or redirects packets, so the client's TCP connection can stay one end-to-end connection with the backend and the figure's "two legs" do not apply. A *TCP proxy* terminates the client connection and opens a second one, copying bytes between them. A **layer 7** balancer parses HTTP (or gRPC), usually terminating the client connection, so it can choose a backend *per request*, retry on another one, and apply routing rules. The [container networking lesson](/networking/#production-networking) covers Service NAT itself. The figure shows the two-connection proxy case. The choice matters with long-lived connections: if one client opens a single persistent connection and sends most of the traffic, a per-connection choice pins all of it to one backend. The book mentions the general structure: callers identify a service, and a load balancer, typically a proxy process, directs each invocation to one of many server processes.[^book-grpc]

The same applies to HTTP/2 and gRPC, which multiplex many requests on one connection. Connection-level balancing there distributes *connections*, not load, so a gRPC client often needs request-level balancing or several connections.

## Pools bound work and go stale

A **connection pool** keeps established connections for reuse and caps how many exist. Both halves are features: reuse avoids repeated TCP and TLS setup, and the cap protects the backend from your own concurrency, a theme shared with the [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/) lesson. Two failure modes follow:

- **Exhaustion.** When every connection is in use, callers wait. That wait needs its own bound; otherwise the pool becomes an unbounded queue. A connection cap bounds request concurrency only when each connection carries one request at a time, as in HTTP/1.1 and the demo below. With HTTP/2 or gRPC multiplexing, a few connections can carry many concurrent requests, so a stream or request admission limit is needed separately.
- **Staleness.** An idle connection can be closed by the server, the proxy or a middlebox (NAT or firewall state also expires) without the client noticing until it writes. RFC 9112 anticipates this race: either side may close at any time, and a client might send a request just as the server closes an idle connection.[^rfc9112-fail] A client may retry automatically only when the request is idempotent or it knows nothing was processed.[^rfc9110-idem]

Checking an idle socket before reuse narrows the window, but cannot remove it; the peer can still close right after your check. That is why retry safety has to come from the request, not from the check.

## What I ran

`pool_and_balancer_demo.py` runs a loopback backend (`127.0.0.1`, OS-chosen port) that closes connections idle for 0.3 s, a small pool, and a model, one request per connection at a time. Actual output on macOS, Python 3.14:

```text
-- part 1a: 6 threads x 3 requests through a pool of 2 --
requests ok: 18/18, connections accepted: 2, most open at once: 2

-- part 1b: pool exhausted, bounded wait --
third acquire with size-2 pool fully checked out: None (gave up) after about 0.2 s

-- part 1c: connection sits idle past the backend's idle timeout --
validate_idle=False: first=ok, after idle gap=closed by peer before reply
validate_idle=True : first=ok, after idle gap=ok

-- part 2: balancing connections versus balancing requests (model) --
client request counts: [90, 10, 10, 10]
round robin per connection -> backend loads [100, 20]
round robin per request    -> backend loads [60, 60]
```

Eighteen requests used two connections because the pool capped concurrency. The unvalidated pool reused a connection the backend had already closed and failed on its first write-and-read. Part 2 is arithmetic, not a measurement.

[Download pool_and_balancer_demo.py](/examples/networking/pool_and_balancer_demo.py)

## Readiness is not a hard drain

In Kubernetes, a Pod that fails its readiness probe is marked unready and is removed from Service endpoints, so future selections skip it once that change has propagated to the proxies, which is asynchronous, not instant.[^k8s-probes] For a Pod being deleted, the EndpointSlice `terminating` condition is set when it receives a deletion timestamp, before its containers likely exit; Service proxies normally ignore terminating endpoints, but may use serving-and-terminating ones if all endpoints are terminating, so rolling updates do not lose traffic.[^k8s-eps] The Pod lifecycle docs say a Pod that shuts down slowly should "finish processing open connections," and that applications needing more, such as session draining, must implement it.[^k8s-life]

Read that precisely. Readiness and endpoint state influence *where new work is routed*, after propagation. An L4 balancer applies that to new *connections*, so new requests on already-open connections can continue; whether an L7 proxy moves new requests off an old connection depends on that proxy. Nothing in readiness closes or migrates established connections, and clients holding pooled connections to the old Pod may keep sending on them. A good shutdown stops accepting new work, answers in-flight requests, tells clients to move on (for example with `Connection: close` or an HTTP/2 GOAWAY), and exits within the termination grace period, which defaults to 30 seconds. That budget already includes any `preStop` hook time, and the process gets SIGKILL when it ends.[^k8s-life] Proxy-specific behavior for existing connections varies, so check the implementation you run. This lesson does not execute Kubernetes; the loopback sketch for stopping a listener versus open connections is in the [container networking lesson](/networking/#production-networking).

## Failure trace

| Observation | Likely cause | Check |
| --- | --- | --- |
| One backend hot, others idle | Per-connection balancing with uneven connections | Requests per connection; request-level balancing |
| First request after idle fails, retry works | Stale pooled connection | Idle timeouts at every hop; pool validation; idempotent retry |
| Callers stall, backend looks fine | Pool exhausted | Pool wait metric; connections held during slow calls |
| Old instance still serves after being removed | Propagation delay, or open connections not drained | Shutdown sequence; GOAWAY or `Connection: close` |
| Timeouts differ by path | Different limits on each leg of a terminating proxy | Compare proxy and backend idle and request timeouts |

<details class="knowledge-check">
  <summary>You mark a backend unready, but it keeps receiving requests from some clients. Why?</summary>
  <p>Unready eventually stops the balancer, after the change propagates, from choosing that backend for new connections (L4) or, depending on the proxy, new requests (L7). Clients with established, pooled connections can keep sending on them, and in-flight requests continue. To actually drain, the backend must signal clients to reconnect (close after the response, or GOAWAY) and the proxy or client must stop reusing the connection; otherwise it persists until an idle timeout or the process exits.</p>
</details>

**Takeaway:** Think of a proxy as two connections with separate limits. Bound pool waits, validate or retry safely around stale connections, balance requests rather than only connections when connections are long-lived, and treat readiness as routing for new work, not as a connection drain.

## References

[^rfc9110-inter]: IETF, [RFC 9110, §3.7 Intermediaries](https://www.rfc-editor.org/rfc/rfc9110#name-intermediaries), June 2022.
[^rfc9110-conn]: IETF, [RFC 9110, §7.6.1 Connection](https://www.rfc-editor.org/rfc/rfc9110#name-connection), June 2022.
[^rfc9110-idem]: IETF, [RFC 9110, §9.2.2 Idempotent Methods](https://www.rfc-editor.org/rfc/rfc9110#name-idempotent-methods), June 2022.
[^rfc9112-persist]: IETF, [RFC 9112, §9.3 Persistence](https://www.rfc-editor.org/rfc/rfc9112#name-persistence), June 2022.
[^rfc9112-fail]: IETF, [RFC 9112, §9.5 Failures and Timeouts](https://www.rfc-editor.org/rfc/rfc9112#name-failures-and-timeouts), June 2022.
[^k8s-probes]: Kubernetes documentation, [Configure Liveness, Readiness and Startup Probes](https://kubernetes.io/docs/tasks/configure-pod-container/configure-liveness-readiness-startup-probes/), "Define readiness probes", read 2026-10-23 (site content mentions features through v1.36).
[^k8s-eps]: Kubernetes documentation, [EndpointSlices, Conditions](https://kubernetes.io/docs/concepts/services-networking/endpoint-slices/#conditions), read 2026-10-23.
[^k8s-life]: Kubernetes documentation, [Pod Lifecycle, Termination of Pods](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/#pod-termination), read 2026-10-23.
[^book-http]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§9.1.2 World Wide Web (HTTP), "TCP Connections"](https://book.systemsapproach.org/applications/traditional.html#tcp-connections), read 2026-10-23. Project reports CC BY 4.0.
[^book-grpc]: Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*, Elsevier, 2012; sixth-edition web book (Version 6.2-dev), [§5.3.2 RPC Implementations, "gRPC"](https://book.systemsapproach.org/e2e/rpc.html#grpc), read 2026-10-23. Project reports CC BY 4.0.
