---
title: "Connection pool"
description: "Run a small pool over loopback TCP to see waiting for a slot spend the request deadline, and why a reused idle connection may already be dead."
readingTime: "8 min"
---

The definition covers why a pool is bounded and why bigger is not always better. This page looks at the two moments where a pool's behaviour decides the caller's outcome: waiting for a slot, and picking up a connection that has been idle. Both are easy to get wrong because they look like network problems when they are really bookkeeping.

## How it works: a slot count, a queue, an idle list

A pool is a counter and a queue guarded by a lock. A caller asks for a connection and one of three things happens.

1. An idle connection is available. It is returned immediately, and it is *reused*: its last use may have been seconds or minutes ago.
2. The count of open connections is below the cap. The pool reserves a slot and opens a new connection, which costs a TCP handshake and possibly a TLS handshake.
3. The cap is reached. The caller waits until someone returns a connection, or until it runs out of time.

Each step has a cost the caller pays from its own deadline. A request that waits 0.4 s for a slot and then needs 0.2 s for a response needs 0.6 s in total, whatever the server's own latency. So the deadline that matters is one budget that covers acquiring a slot, connecting and the response, rather than separate timeouts that each look reasonable. A pool can also bound server load by bounding concurrency, but only for protocols where one connection carries one request at a time. In HTTP/2 a single connection carries many concurrent streams, limited by the peer's `SETTINGS_MAX_CONCURRENT_STREAMS`, which initially has no limit,[^deep-connection-pool-h2] and in QUIC (and so HTTP/3) the limit is `max_streams`.[^deep-connection-pool-quic] A cap of two connections does not mean two requests in flight with those protocols.

Reuse brings the second problem. HTTP says plainly that a client, server or proxy "MAY close the transport connection at any time," so a client "might have started to send a new request at the same time that the server has decided to close the 'idle' connection."[^deep-connection-pool-close] The pool cannot know a connection is dead until it tries to use it.

<figure class="lesson-figure">
  <a href="/images/terms/connection-pool.svg" target="_blank" rel="noopener noreferrer"><img src="/images/terms/connection-pool.svg" width="960" height="440" loading="lazy" alt="Top: a timeline from 0 to 0.6 seconds for six simultaneous requests through a pool capped at 2 connections with a 0.5 second deadline. Requests 0 and 1 are served from 0 to 0.2, requests 2 and 3 wait 0.2 seconds and are served until 0.4, and requests 4 and 5 wait 0.4 seconds and are cut off by the 0.5 second deadline while being served. Bottom: four ordered steps where a first request succeeds and the connection goes idle, the server closes its end, a reused connection fails because the read finds it closed, and a retry on a new connection succeeds because the request is safe to repeat." /></a>
  <figcaption>The cap turns excess concurrency into waiting, and the waiting spends the deadline. An idle connection is a bet that the server has not closed it.</figcaption>
</figure>

## Read the code: a real pool over loopback

[connection-pool.py](/examples/terms/connection-pool.py) is a small illustration, not a production pool. It uses loopback only, ephemeral ports, bounded threads, and a 20-second `signal.alarm` as the total deadline, and it closes everything it opens. The part to read is how `acquire` spends the same deadline on both waiting and connecting:

```python
def acquire(self, deadline):
    with self.cond:
        while True:
            if self.idle:
                return self.idle.pop(), True
            if self.open < self.cap:
                self.open += 1  # (max_open bookkeeping omitted)
                break
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise AcquireTimeout()
            self.cond.wait(remaining)
    remaining = deadline - time.monotonic()  # (the real code also checks remaining <= 0
    # and frees the slot if the connect fails)
    return socket.create_connection(self.addr, timeout=remaining), False
```

The caller's `attempt` function applies the *same* deadline to the write and the read, and discards (closes, and frees the slot for) any connection on which a timeout occurs, because a reply may still be on its way and the connection cannot be reused safely. Run it with `python3 connection-pool.py`. It is stdlib-only and POSIX-only (it uses `signal.alarm`), and it exits 1 on a wrong result. On macOS (Darwin arm64, Python 3.14.5) it exited 0 in repeated runs; Linux and Windows were not run. Timing lines are measured and vary a little. The checks are written to hold under that variation, so a typical run looked like this:

```text
1. cap 2, six simultaneous requests, 0.2 s service time, 0.5 s deadline each
  request 0: ok                                   finished 0.2 s, got a connection after 0.0 s
  request 1: ok                                   finished 0.2 s, got a connection after 0.0 s
  request 3: ok                                   finished 0.4 s, got a connection after 0.2 s
  request 2: ok                                   finished 0.4 s, got a connection after 0.2 s
  request 4: expired waiting for the response     finished 0.5 s, got a connection after 0.4 s
  request 5: expired waiting for the response     finished 0.5 s, got a connection after 0.4 s
  ok=4 expired=2; pool opened at most 2 connections; the server saw at most 2 open at once (2 accepted)
2. A reused idle connection that the server already closed
  request 1 on a fresh connection: OK 1 (reused=False); connection returned to the idle list
  request 2 on the reused connection: the write was accepted locally, the read found a closed connection
  retry of request 2 (safe only because it is idempotent): OK 2 (reused=False)
  the server logged ['REQ 1', 'REQ 2']; request 2 appears once because the dead connection never delivered it
OK
```

Interpretation. In the first scenario the cap works as designed: the pool opened two connections, and the server never saw more than two. The cost is time. Requests 2 and 3 wait 0.2 s and still finish. Requests 4 and 5 get a connection after 0.4 s, which leaves 0.1 s for a 0.2 s job, so they expire, and the program counts them as expired during the response, not at acquisition: waiting consumed the budget the response then lacked. In the second scenario the server closes after replying. The reused connection looks fine to the pool and `sendall` succeeds, because the write only reaches the local kernel. The read then finds end-of-file, which is the sign of a stale connection, and the retry uses a fresh one. The retry is only correct here because the request is safe to repeat (an automatic retry of a request that may have reached the server is permitted only for idempotent methods, or when the client knows it was not processed).[^deep-connection-pool-retry]

## Failure case: timeouts that leave work behind, and retries that multiply it

When a request times out, the work does not necessarily stop. The server may still be processing it, or may even finish it after the pool has closed the connection. Request 4 in the experiment expired, but the server was already doing the job. A caller that retries immediately adds load to a service that is already slow, so retries need a budget and backoff, as in [timeouts, deadlines and retry amplification](/networking/timeouts-deadlines-and-retry-amplification/). The same reasoning applies to the instances: each application instance has its own pool, so the server sees instances times the cap, and the standard advice is that a client should limit the connections it keeps to one server.[^deep-connection-pool-conc]

| Situation | What the pool sees | What it should do |
| --- | --- | --- |
| Cap reached | No free slot | Wait only up to the remaining deadline, then fail fast |
| Timeout while waiting for the response | Unknown outcome | Discard the connection, do not retry blindly |
| Idle connection closed by the server | Read finds EOF, or a reset | Discard, retry once on a new connection only if safe to repeat |
| HTTP/2 or HTTP/3 connection | Streams, not connections, carry the concurrency | Limit streams as well as connections |

## Related mechanisms

The [connection pools and database limits](/system/learn/connection-pools-and-database-limits/) lesson sizes pools against server limits. [Proxies, load balancers and connection pools](/networking/proxies-load-balancers-and-connection-pools/) covers the other side of the same connections, and [backpressure and bounded concurrency](/networking/backpressure-and-bounded-concurrency/) explains why waiting beats unbounded queues. The existing experiment [pool_and_balancer_demo.py](/examples/networking/pool_and_balancer_demo.py) is a related tested example, and [TCP](/notebook/tcp/) covers what "the write was accepted" does and does not mean.

<details class="knowledge-check">
<summary>A service has a pool of 10 connections to a database. Each request has a 1 s deadline. Under load every request waits about 0.9 s for a connection and then needs 0.3 s for the query. What does the caller see, and does raising the pool size to 100 clearly help?</summary>

Each request needs about 1.2 s in total (0.9 s waiting plus 0.3 s of query), so most expire around the 1 s deadline, usually while waiting on the response, and the database may still run the queries whose callers gave up. Raising the pool to 100 reduces the waiting only if the database can do more work in parallel. If the database was the bottleneck, ten times the connections can just increase contention and make each query slower, and the instances times pool size product may exceed the server's own connection limit. Measure the server's capacity first and size the pool to it.

</details>

## Takeaway

A pool turns excess concurrency into waiting, and the deadline must cover acquiring, connecting and the response together. An idle connection is a bet that the other side has not closed it, so be ready to discard it and retry only when the request is safe to repeat. Count streams as well as connections for multiplexed protocols.

## References

[^deep-connection-pool-h2]: IETF, [RFC 9113](https://www.rfc-editor.org/rfc/rfc9113.html#section-5.1.2), §5.1.2 "Stream Concurrency" and §6.5.2 "Defined Settings": `SETTINGS_MAX_CONCURRENT_STREAMS` limits concurrently active streams; "Initially, there is no limit to this value" and it is recommended to be no smaller than 100.
[^deep-connection-pool-quic]: IETF, [RFC 9000](https://www.rfc-editor.org/rfc/rfc9000.html#section-4.6), §4.6 "Controlling Concurrency": an endpoint limits the cumulative number of incoming streams a peer can open, with limits set by transport parameters and `MAX_STREAMS` frames. HTTP/3 runs over QUIC streams.
[^deep-connection-pool-close]: IETF, [RFC 9112](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.5), §9.5 "Failures and Timeouts": a client, server or proxy MAY close the connection at any time; a client might send a request just as the server closes the idle connection.
[^deep-connection-pool-retry]: IETF, [RFC 9112](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3.1), §9.3.1 "Retrying Requests," which refers to [RFC 9110](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2), §9.2.2 "Idempotent Methods," for when a client can automatically retry.
[^deep-connection-pool-conc]: IETF, [RFC 9112](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.4), §9.4 "Concurrency": "A client ought to limit the number of simultaneous open connections that it maintains to a given server," and a server might reject traffic with an excessive number of open connections from one client.
