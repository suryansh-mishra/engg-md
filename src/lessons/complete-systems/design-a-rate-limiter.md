---
title: "Design a rate limiter"
subtitle: "The limit is only as exact as the place where the check and the update happen as one step, and a distributed limiter has to say how inexact it is."
description: "A bounded rate limiter design: a token bucket per API key, an atomic check-and-update, the tradeoffs between local, shared, and leased budgets, what sharding does to a global limit, and what to do when the state store is down."
readingTime: "12 min"
---

A rate limiter answers one question many times a second: may this caller do this now? Counting is easy on one machine. The design work begins when several gateways must share one budget, when the state store fails, and when someone asks whether the limit is exact.

## Scope and invariants

Assume a public HTTP API behind four gateway instances. These numbers are illustrative: each API key may sustain 100 requests per minute, with a burst of up to 20 at once. Over any interval of `t` seconds, the target is to admit at most `20 + (100/60) × t` requests per key, to answer the rest with `429 Too Many Requests`, and to say when to retry.

Invariants and promises:

1. For one key, the decision to admit and the update to the count happen as one indivisible step.
2. The limit is exact only within a stated scope. Beyond that scope, the lesson states a bound on the error.
3. When the state store is unreachable, a documented policy applies per route: allow, deny, or fall back to a local budget.
4. Rejected requests do not consume backend capacity, which is the point of the limiter. See [Concurrency and capacity](/system/learn/concurrency-and-capacity/).

A rate limiter protects capacity and shares it fairly. It does not by itself defeat a distributed attack: one author's treatment notes that rate limiting is not a full defence against a distributed denial of service.[^vitillo]

## Minimal topology

Load balancer, four gateway instances that run limiter middleware, a shared state store (a Redis-style in-memory store here), and the backend. The gateway computes the key from the API key (or the IP address for unauthenticated routes), asks the limiter, and either forwards or answers `429`. Rules such as the limit and the burst live in configuration, not in code. On a rejection, return `429` with a `Retry-After` value; RFC 6585 defines `429`, says it does not define how callers are identified or counted, and says `429` responses must not be stored by caches.[^rfc6585]

## Choosing the algorithm

- **Fixed window counter.** Count requests per calendar minute. Cheap, but at a window boundary a client can spend one window's limit at the end and the next at the start: with a limit of 5 per minute, the reference design shows 10 requests succeeding within a rolling minute.[^xu1-rl]
- **Sliding window counter.** Weight the previous window's count to smooth the boundary. It is an approximation, and storing two counters per key keeps it cheap.[^xu1-rl][^vitillo]
- **Token bucket.** A bucket holds up to `capacity` tokens and refills at a steady rate; each request takes one. It matches the promise "sustained rate with a bounded burst", and its state is two numbers per key: tokens and the time of the last refill.[^xu1-rl]

We choose the token bucket with capacity 20 and a refill rate of 100 per minute.

## Check and update must be one step

The naive version reads the count, decides, and writes the new count. Two gateways can read the same value before either writes, as in the figure: with one token left, both see it, both admit, and one token is spent twice. Atomicity can come from several places. A database transaction that takes a proper row lock (or a conditional update or compare-and-swap) is correct, at the price of latency and contention on a hot key. The reference design says locks slow the system and points instead to a Lua script or a sorted-set approach in the shared store.[^xu1-rl] The Redis documentation shows a related hazard even for a simple counter: if a client increments a key but does not complete the follow-up `EXPIRE`, the key can leak, and the documentation's fix is to turn the pair into a single Lua script.[^redis] Another treatment says the fetch, update, and write must be made atomic, for example with a get-and-increment or a compare-and-swap.[^vitillo]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-core-rate-limiter-atomic-check.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-core-rate-limiter-atomic-check.svg" width="960" height="540" loading="lazy" alt="Two panels. In the left panel two gateways read a one-token bucket, both allow, and both write zero, so two requests are admitted for one token. In the right panel each gateway runs one script that reads and writes together, so the first is allowed and the second is rejected with 429. A box lists where the budget can live and the policies for an unreachable store." />
  </a>
  <figcaption>Figure 1. A separate read and write lets two gateways spend one token twice. A single atomic script admits one and rejects the other. The box lists the budget placements and failure policies discussed below.</figcaption>
</figure>

A sketch of the single step, as a store-side script (not tested against any particular store):

```text
tokens, ts = read(bucket)  or  (capacity, now)
t = max(now, ts)                     -- stored time never moves backward
tokens = min(capacity, tokens + (t - ts) * rate)
allowed = tokens >= 1
if allowed: tokens = tokens - 1
write(bucket, tokens, t)
set expiry to (capacity - tokens) / rate seconds   -- the time until the bucket would be full
return allowed, tokens
```

Whatever the store, the property to demand is that nothing else can touch the bucket between the read and the write.

Two details in the sketch matter. First, the stored timestamp is `t`, not `now`. If the script wrote `now` and the clock then stepped backward, the stored timestamp would move backward with it, and when the clock recovered the interval already counted would be refilled a second time. Keeping the stored time non-decreasing prevents that double refill. The price is that after a backward step, refill pauses until the clock catches up, so a large step starves the bucket; treat a step larger than a stated bound as a clock fault and alarm on it instead of silently waiting. A forward step is the opposite error: it refills the bucket early, by at most `capacity` tokens, one burst. A monotonic clock owned by one process avoids both, but it does not survive failover to another process. Second, idle keys may be expired only once the bucket would be full, because a full bucket is indistinguishable from a missing one. Expiring earlier would hand a throttled key a fresh full bucket.

A replicated store with quorum reads and writes does not remove the problem. Read and write quorums that overlap (R + W > N) do not by themselves guarantee that a read returns the latest completed write. That also depends on how versions are compared, whether a write completed on a true quorum, and what concurrent writes do. Even when it holds, a quorum read followed by a quorum write is still two steps. This is our inference from the quorum description; the source covers quorum overlap, not linearizability or atomic read-modify-write.[^petrov]

### Whose clock?

`now` has to come from one source for a given bucket. If each gateway supplies its own wall clock, a gateway whose clock lags passes an older `now` than another, and the refill amount is wrong by the skew. With the non-decreasing `t` above the error cannot run backward, but it can still be wrong by the skew. A fixed-window design is more exposed: gateways with different clocks disagree about which window a request falls into. Prefer the state store's clock, or derive time inside the script. See [Clocks and causality](/system/learn/clocks-and-causality/).

## Local, shared, or leased budgets

| Placement | What it gives | What it costs |
| --- | --- | --- |
| Local bucket per gateway, each with rate and burst divided by 4 | No network hop; if the gateway count is fixed and the shares sum to the original, the total cannot exceed the limit | Unfair when the load balancer sends one key mostly to one gateway: that gateway rejects while others hold unused tokens |
| One shared bucket per key | Exact for that key within the shared store | An extra round trip per request, and the store becomes a dependency |
| Leased batches: each gateway takes, say, 5 tokens from the shared count and spends them locally | Fewer round trips; the shared count never goes negative | A shared count of at least zero is not the original burst bound; see below. Tokens leased to an idle gateway are unavailable to others until they expire or are returned |

One author puts the trade directly: batching updates in memory lowers load on the shared store at the cost of accuracy.[^vitillo] The reference design advises against sticky sessions that pin a client to one limiter instance and recommends a centralized store instead.[^xu1-rl] See [Load balancing and health checks](/system/learn/load-balancing-and-health-checks/).

### Leases can exceed the burst bound

Take capacity 20, four gateways, and lease size 5. Each gateway leases 5, so 20 tokens are outstanding and the shared count is 0. Nobody spends. About 12 seconds later the shared bucket has refilled to 20, because it does not know the leased tokens are still unspent. Each gateway leases 5 more. Now each holds 10, and all four can spend them in the same instant: 40 requests at once, against a promised burst of 20. The shared count never went below zero, and the original envelope was still broken. Two ways out:

- **Accept and bound the overshoot.** State it: the burst can reach capacity plus outstanding leases, 20 + 20 = 40 here, and give leases a short lifetime.
- **Make the bound strict.** Cap the shared bucket's fill at `capacity − outstanding leased tokens`, record each lease with an expiry, and have a gateway stop spending a lease before it expires, with a margin for clock skew, so that expired tokens cannot be reused after they are re-credited. Or use a real window quota or escrow protocol, which moves budget between owners under explicit rules. This costs protocol complexity, and a crashed gateway's tokens stay unavailable until the lease expires.

### Sharding does not make a global limit exact

Shard the store by key and each key's bucket lives on one shard, so a per-key limit stays exact. A limit across many keys, such as "1,000 per minute for a whole tenant", is different. Suppose the tenant's traffic hashes onto four shards, each holding an independent bucket with a quarter of the rate (250 per minute) and a quarter of the burst (5), each owned by one shard with no resets. Then the four cannot admit more than the tenant's envelope in total. What this design costs is underutilization, not overshoot: if one shard receives most of the tenant's traffic it is cut off at 250 per minute while the others sit idle. A strict tenant-wide limit with full use of the budget needs either a single owner for the tenant's bucket, the common choice and a possible hot spot (see [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/)), or an escrow or static-allocation protocol that moves budget between buckets. The bound breaks if shares do not sum to the original, if resharding or a restart gives a bucket a fresh full burst, or if a failed-over replica restores an older count. Across data centers, the reference design says to synchronize with eventual consistency, so cross-region limits are approximate by design.[^xu1-rl] After a failover to an asynchronous replica, the restored count can be older, so say that the limit may be briefly exceeded then; see [Failover and split brain](/system/learn/failover-and-split-brain/).

## When the state store is down

A limiter in the request path adds a dependency to every request. Give the call a short, explicit timeout, then apply a policy chosen per route:

- **Fail open** keeps the API available but removes protection exactly when something is wrong. One author argues that serving from the last known state, in effect failing open, is generally safer for a rate limiter, and frames it as the availability side of the CAP trade.[^vitillo] See [CAP and PACELC](/system/learn/cap-and-pacelc/).
- **Fail closed** protects the backend but turns a limiter outage into an API outage. It suits routes where an abusive burst is costlier than downtime, such as password attempts.
- **Local fallback** applies a small per-gateway bucket while the store is unreachable. Divide both the rate and the burst: with four gateways, 25 per minute and a burst of 5 each. That is an assumption about the gateway count. If autoscaling runs eight gateways, the same shares sum to twice the limit unless each gateway recomputes its share from the live count, and a restarted gateway starts with a full local burst.

Switching between the store and local budgets also has a cost at the seam. During the outage the caller spends local budgets. When the store returns, its bucket for the key has refilled, perhaps to full, and nothing charged it for the local spending, so the caller can spend a full shared burst on top. That is one extra burst per switch, not one window's worth in total: if the store flaps, every recovery repeats it. Either state the scenario explicitly (for example, at most one extra burst per recovery, with a minimum time before returning to the store), have gateways report their local counts so the store can be debited, or admit that the limiter gives no hard global bound across failover.

## Worked trace

Key `K` starts with a full bucket of 20 tokens.

1. A client sends 25 requests in 100 ms, spread across the gateways. Each calls the atomic script. Twenty are admitted; five find less than one token and receive `429`. Refill is about 1.67 tokens per second, so the missing token takes about 0.6 seconds, and the response carries `Retry-After: 1`.
2. A client that honors the header waits and succeeds. A client that retries immediately in a loop gets more `429`s; clients should back off, as in [Retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/). See [Errors and retry contracts](/system/learn/errors-and-retry-contracts/).
3. The shared store times out for 40 seconds. The `/login` route is configured to fail closed and answers `503`. The general API falls back to each gateway's local bucket (25 per minute, burst 5). Traffic for `K` that the load balancer concentrates on one gateway sees `429` earlier than the 100-per-minute limit suggests.
4. The store recovers. Its bucket for `K` has refilled during the outage, so `K` can spend up to one full shared burst on top of what it spent locally. The design accepts one extra burst per recovery, holds gateways on the local budget for a minimum time before switching back, and logs the overshoot.

## Alternatives

- **Rate limit at the edge only** is cheap and blocks early, but it cannot see per-user rules deep in the application.
- **Load shedding** reacts to local overload, while rate limiting enforces a quota using shared state per caller.[^vitillo] You often want both.
- **Hard versus soft limits.** A soft limit tolerates occasional overshoot, which usually allows cheaper, more available designs.[^xu1-rl]

<details class="knowledge-check">
<summary>Two gateways each read a bucket with one token left and both admit a request. What property was missing, and what is one way to supply it?</summary>

The check and the update were not one indivisible step, so a second read could happen between the first gateway's read and write. Make them atomic in the state store: a single script, a transaction with a proper row lock, or a conditional operation such as a compare-and-swap that updates the bucket only if it is unchanged, so the second caller sees zero tokens or retries.

</details>

**Takeaway:** a distributed limiter is exact only where one atomic bucket has one owner. Make the check and update one step, keep time non-decreasing and state in one place per bucket, say plainly where sharded, leased, or fallback budgets can exceed the envelope and by how much, and decide the failure policy for each route before the store fails.

## References

[^xu1-rl]: Alex Xu, *System Design Interview: An Insider's Guide*, 2nd ed., ch. 4, "Design A Rate Limiter," user-supplied PDF (no printed folios; PDF pp. only). Algorithms PDF pp. 54–62 (fixed-window boundary burst, PDF p. 59); race condition, locks versus a Lua script or sorted sets, and sticky sessions, PDF pp. 66–67; multi-data-center eventual synchronization and hard versus soft limiting, PDF pp. 67–69. The book's numbers are its own illustrations.
[^vitillo]: Roberto Vitillo, *Understanding Distributed Systems*, version 1.0.4 (February 2021; not verified as a later edition), ch. 17.3, "Rate-limiting," printed pp. 178–184 (PDF pp. 180–186; PDF = printed + 2). Quota per key, `429` with `Retry-After`, rate limiting versus load shedding, bucketed sliding-window counters, atomic get-and-increment or compare-and-swap, batching for accuracy versus load, and fail-open reasoning framed with CAP.
[^redis]: Redis, ["INCR,"](https://redis.io/docs/latest/commands/incr/) section "Pattern: rate limiter," retrieved 2026-10-23. Describes the counter-per-key pattern, the leaked-key race when `INCR` succeeds but `EXPIRE` does not run, and turning the pair into a Lua script sent with `EVAL`.
[^rfc6585]: M. Nottingham and R. Fielding, ["RFC 6585: Additional HTTP Status Codes,"](https://www.rfc-editor.org/rfc/rfc6585) section 4, "429 Too Many Requests," retrieved 2026-10-23. Defines the status, does not define how callers are identified or requests counted, and says `429` responses must not be stored by a cache.
[^petrov]: Alex Petrov, *Database Internals* (O'Reilly, 2019), ch. 11, "Tunable Consistency" and "Quorums," printed pp. 235–236 (PDF pp. 255–256; PDF = printed + 20). Source for quorum overlap (R + W > N); the claim that quorums do not by themselves make a read-modify-write atomic is this lesson's inference.
