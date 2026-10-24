---
title: "Connections, presence, and reconnects"
subtitle: "A connection is process-local state, presence is an expiring guess about it, and a reconnect is a new request that must pass every check again."
description: "Model realtime connections, heartbeat-based presence, and reconnect storms, and see why permissions and tenant boundaries must be re-checked on reconnect and at delivery."
readingTime: "7 min"
---

A realtime connection ties a user to one specific server process, and "online" is a derived guess about whether that tie still exists. Both can be wrong for a while after a network break, so the design has to say how wrong and for how long.

## Connections live in one place

A WebSocket or SSE stream is held by a single server process, so a message for a user can be pushed only by the process that holds the stream. Something must therefore map users to the servers holding their connections, or broadcast to all of them. This is why the web tier is usually kept stateless except for this registry. See [Stateless services and session state](/system/learn/stateless-services-and-session-state/) and [Polling, SSE, and WebSockets](/system/learn/polling-sse-and-websockets/) for how a reconnecting client regains its position.

## Presence is a heartbeat lease

Marking a user offline on every disconnect makes the indicator flip whenever a network blips, for example in a tunnel. The chat design in the source instead has online clients send a heartbeat every few seconds; a user is online if one arrived within a timeout. It uses a 5-second heartbeat and a 30-second timeout, which the book says were chosen arbitrarily to show the logic.[^xu-presence]

The reason it is only approximate is that silence cannot tell a crashed peer from a slow one or a lost message, so no perfect failure detector exists and timeouts are a trade-off.[^vit-fd] A lease that expires without renewal is the right model, but it is only a hint. For mutual exclusion you need fencing, covered in [Leases and fencing tokens](/system/learn/leases-and-fencing-tokens/).

**Checked example, with illustrative numbers.** A client sends heartbeats at 0, 5, and 10 seconds, then loses its connection. With a 30-second timeout, its deadline is 10 + 30 = 40 seconds. If a heartbeat arrives at 22 seconds, the deadline moves to 52 and the user never appears offline. If none arrives, the user is shown offline at 40 seconds, and a client that crashed right after its last heartbeat looks online for up to 30 seconds. A shorter timeout reduces that lag but flaps more. The 30-second bound assumes the checking server has a stable clock and evaluates the deadline on time; a cached status, a delayed poll or sweep, or a clock jump makes what observers see later or earlier than that. Heartbeat write cost also scales with users: 1,000,000 users heartbeating every 5 seconds is 200,000 writes per second.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/realtime/presence-heartbeat-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/realtime/presence-heartbeat-timeline.svg" width="960" height="540" loading="lazy" alt="Two timelines. In the first, heartbeats at 0, 5, and 10 seconds, a drop until 22 seconds, a heartbeat at 22 moves the deadline from 40 to 52 seconds and the user stays online. In the second, no further heartbeat arrives and the user is marked offline at 40 seconds. A note says a crash right after a heartbeat looks online for up to 30 seconds." />
  </a>
  <figcaption>Timeouts trade detection lag for flapping. The numbers are illustrative.</figcaption>
</figure>

## Storing presence

A sorted set keyed by user, scored by last-heartbeat time, supports this directly: write the score on each heartbeat, read recent members by score range, and remove stale ones by score range.[^redis-zset] Redis expiry applies to whole keys, not to individual set members, so a per-user key with a time to live is a different design from one set that you sweep yourself.[^redis-expire] Take the score from server clocks rather than client clocks, which disagree. Server clocks, plural, also drift and jump, and there is no single global trusted clock, so treat every deadline as approximate; see [Clocks and causality](/system/learn/clocks-and-causality/).

### Several devices and stale disconnects

A user can be connected from a phone and a laptop, and a reconnecting phone can open its new connection before the server notices that the old one died. If the registry stores one `online` entry per user, the old connection's late disconnect event deletes the new registration. Instead, key presence per connection: a per-user sorted set whose members are connection IDs (or `user:conn` members in one set), scored by last heartbeat. The user is online if any member is live, and a disconnect removes only its own connection ID, which makes it a compare-and-delete by that ID.

**Interleaving.** The phone's connection `c1` drops silently. The phone reconnects as `c2` at 50 seconds and registers. At 52 seconds the server finally processes `c1`'s close. With a per-user entry, that close marks the user offline although `c2` is live. With members `c1` and `c2`, it removes only `c1`, and the user stays online through `c2`.

For large groups, the source suggests fetching status on entry or refresh instead of broadcasting every change.[^xu-presence] Yjs awareness follows the same idea: each client's state is rebroadcast periodically, and a peer silent for 30 seconds is treated as offline.[^yjs-awareness]

| Signal | What it shows | What it does not show |
| --- | --- | --- |
| TCP connection open | A path existed recently | The app is running or the user is present |
| WebSocket pong | The peer's endpoint answered | Any business message was handled |
| Recent heartbeat | The client sent something within the timeout | Anything about the last few seconds |
| Timeout elapsed | No heartbeat was seen | That the client is gone |

## Reconnects

After an abnormal close, the WebSocket specification says the first reconnect should wait a random delay, with 0 to 5 seconds suggested as reasonable, and later attempts should use truncated binary exponential backoff.[^rfc6455] Capped backoff with jitter is also the general guidance for retries.[^vit-retry]

Without jitter, 1,000,000 clients dropped by one server restart retry on the same schedule. Spreading first attempts uniformly over 5 seconds is an average of 200,000 attempts per second instead of 1,000,000 at once. The server should also shed or limit new connections; see [Load balancing and health checks](/system/learn/load-balancing-and-health-checks/) and [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/).

## Checks on connect and at delivery

A reconnect is a new request, so authenticate it again and verify the tenant. Browsers send an `Origin` header on a WebSocket handshake and servers should reject unacceptable origins with 403, but non-browser clients can set any `Origin`, so it is not authentication.[^rfc6455] A connection that outlives a permission change is also a hazard. If a user is removed from a room or tenant while connected, an authorization check made only at connect time keeps delivering. Check access at delivery too, or close affected connections when access changes. See [Authentication and authorization](/system/learn/authentication-and-authorization/) and [Tenant boundaries](/system/learn/tenant-boundaries/).

<details class="knowledge-check">
<summary>Knowledge check: a user's phone loses signal for 12 seconds. With a 5-second heartbeat and 30-second timeout, does the contact list show them offline? What if the phone dies instead?</summary>

No for the 12-second drop: the next heartbeat arrives before the 30-second deadline, so the status never changes. If the phone dies, nothing arrives and the user shows offline up to 30 seconds after the last heartbeat. Either way the status is a time-bounded guess.

</details>

**Takeaway:** presence is a lease-style estimate, so state its timeout and staleness, jitter reconnects, and re-run authentication and authorization on every connect and delivery.

## References

[^xu-presence]: Alex Xu, System Design Interview: An Insider's Guide, Volume 1, 2nd ed., ch. 12 "Design a Chat System," online presence section, PDF pp. 194-197 (printed page numbers were not recoverable from the PDF used). Login/logout flows, the heartbeat mechanism, the 5-second heartbeat and arbitrary 30-second timeout, and fetching presence on entry or refresh for large groups.
[^vit-fd]: Roberto Vitillo, Understanding Distributed Systems, v1.0.4 (Feb 2021), ch. 7 "Failure detection," PDF pp. 59-60 (printed page 58 is visible on PDF p. 60; no printed number was verified for PDF p. 59). This is the only edition verified; no second edition was assumed.
[^vit-retry]: Roberto Vitillo, Understanding Distributed Systems, v1.0.4 (Feb 2021), ch. 16 "Downstream resiliency," section 16.2.1 "Exponential backoff," printed pp. 171-172 (PDF pp. 173-174). Capped exponential backoff and jitter.
[^rfc6455]: I. Fette and A. Melnikov, [RFC 6455, "The WebSocket Protocol"](https://www.rfc-editor.org/rfc/rfc6455), section 7.2.3 "Recovering from Abnormal Closure," p. 44 (random first delay, truncated binary exponential backoff); section 10.2 "Origin Considerations," p. 50 (servers should verify Origin and respond 403); section 10.1 (non-browser clients can set any Origin).
[^redis-zset]: Redis documentation, ["Redis sorted sets"](https://redis.io/docs/latest/develop/data-types/sorted-sets/), read 23 Oct 2026. Members ordered by score; ZADD, ZRANGEBYSCORE, ZREMRANGEBYSCORE; most operations are O(log n) plus the result size.
[^redis-expire]: Redis documentation, ["EXPIRE"](https://redis.io/docs/latest/commands/expire/), read 23 Oct 2026. Timeouts are set on keys.
[^yjs-awareness]: Yjs documentation, ["Awareness"](https://docs.yjs.dev/api/about-awareness), read 23 Oct 2026. Awareness is defined in y-protocols, each client state carries a clock, and a peer that sends no update for 30 seconds is marked offline, so clients rebroadcast periodically.
