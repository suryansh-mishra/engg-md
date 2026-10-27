---
title: "Case: a rate limiter"
subtitle: "A token bucket is a few lines of arithmetic and a surprising number of ways to be wrong. Integer lazy refill, a monotonic tick, one atomic reference per key, overflow that saturates, and an eviction rule that never hands tokens back."
description: "Build an in-process per-key token bucket limiter in Java 21: lazy integer refill that keeps the leftover fraction of a period, wrap-safe monotonic time, a compare-and-set loop per key, saturating overflow rules, a hard bound on tracked keys with an eviction rule that never resets an active bucket, and a deterministic stale-clock interleaving test."
readingTime: "23 min"
---

A rate limiter answers one question many times a second: *may this caller proceed right now?* The question looks easy, and the first implementation is usually a counter and a timestamp. It then misbehaves in ways that only appear under load or in odd conditions. Two threads both see one token left and both take it. A clock adjustment drains every bucket. A burst straddles a window boundary and doubles the intended limit. A flood of distinct keys fills memory, and the fix for that, throwing the oldest entry away, quietly hands the busiest abusers a fresh allowance.

This studio builds a bounded Java 21 limiter and makes its guarantee precise: for each key, the number of permits admitted by tick *t* never exceeds *capacity plus refill times the number of whole periods elapsed*, however threads interleave, and the memory used never exceeds a configured number of keys. As in every studio in this section, the guarantee is **in-process**: it holds for threads sharing one `TokenBucketLimiter` object. The last section covers what changes when the limit has to hold across a fleet.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-rate-limiter.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-rate-limiter.svg" width="960" height="540" loading="lazy" alt="Three panels and a band. Left: lazy refill on a time axis where 25 ticks with a 10-tick period credit two whole periods and keep five leftover ticks. Middle: a fixed window counter admitting 20 requests across a window boundary versus a token bucket admitting 10. Right: a bounded key table where only buckets that would be full may be evicted and otherwise a new key is refused. Bottom: a read, compute, compare-and-set loop per key and four overflow and clock rules." /></a>
  <figcaption>Figure 1. Integer refill in whole periods, a compare-and-set loop per key, a bounded key table, and clock and overflow rules that fail safe.</figcaption>
</figure>

## S0. Scope

Requirements:

1. `tryAcquire(key)` and `tryAcquire(key, permits)` return a decision: allowed or not, the tokens remaining, and a retry hint.
2. Each key has its own bucket of at most `capacity` tokens, refilled by `refillTokens` every `refillPeriodNanos`.
3. A multi-permit request is all or nothing.
4. Many threads may call concurrently, including for the same key.
5. The number of tracked keys is bounded.
6. Time comes from an injected monotonic ticker.

Non-goals:

- No shared state across processes, and no distributed coordination. A limiter that must hold across a fleet is a different system.
- No sliding-window log, no concurrency limiter, no priorities or load shedding. Production systems often run several kinds of limiter side by side; Stripe's engineering write-up describes four in use, a request rate limiter, a concurrent requests limiter and two load shedders, and recommends starting with the request rate limiter.[^stripe] This studio builds that first kind.
- No blocking. A denied caller gets an answer and a retry hint; it is not queued.

## S1. Model

The token bucket idea is old and simple, and Stripe's description is the clearest short statement: each user has a bucket, every request removes a token, tokens slowly drip back in, and if the bucket is empty the request is rejected.[^stripe] The bucket holds at most `capacity` tokens, which is the permitted burst. The refill rate is the long-run average. Both numbers are integers here.

Each key's state is a small immutable record:

```java
private record Bucket(long tokens, long lastRefill, boolean evicted) { }
```

`tokens` is the current balance. `lastRefill` is the tick up to which refill has been credited; it only moves forward by whole periods. `evicted` is a marker the eviction path uses and S4 explains. A bucket is never mutated in place. Changing a key means building a new `Bucket` and swapping it in atomically.

There is nothing running in the background. This is **lazy refill**: instead of a timer adding tokens, each call works out how many tokens *would have* arrived since `lastRefill` and credits them first. A key that nobody calls costs no CPU. The price is that every call does a little arithmetic, and that the arithmetic must be exactly right.

## S2. API

```text
TokenBucketLimiter(long capacity, long refillTokens, long refillPeriodNanos, int maxKeys, Ticker ticker)
Decision tryAcquire(K key)
Decision tryAcquire(K key, long permits)
int      trackedKeys()
```

`Decision` is a record of `allowed`, `remaining` and `retryAfterNanos`. When allowed, the retry hint is zero. When denied, the hint is the earliest wait after which the *same request* could succeed if nobody else consumed anything, and it saturates to the largest `long` rather than overflowing.

`permits` must be between one and the capacity. A request for more than the capacity could never succeed, so it is rejected as an illegal argument instead of being denied forever with a misleading retry hint. A new key arriving when the table is full of busy buckets throws `TooManyKeysException`. The limiter *fails closed*: it refuses rather than admit an untracked key or exceed its memory bound.

The constructor rejects zero or negative parameters. A refill period of zero would divide by zero in the refill arithmetic; failing at construction moves the error to the place where the bad value was supplied.

## S3. State and invariants

- **I1. Admission bound.** For a key whose bucket started full at tick t0, the total admitted by tick t is at most `capacity + refillTokens * floor((t - t0) / period)`. Tokens enter a bucket only through refill, and refill credits whole periods only.
- **I2. Range.** The token count is never negative and never above `capacity`, so `remaining` is always inside that range.
- **I3. No loss or invention.** The leftover fraction of a period is kept, because `lastRefill` advances by whole periods, not to the current tick.
- **I4. Atomic decisions.** Each decision is computed from one consistent `Bucket` and committed with one compare-and-set, so two threads cannot both spend the same token.
- **I5. Bounded keys.** The number of tracked keys never exceeds `maxKeys`.
- **I6. Eviction never grants tokens.** A bucket is evicted only if it would be full at the current tick, so a drained key cannot reset itself by being evicted.

I1 is the test oracle. It is a *bound*, not an equality, because callers may not use all their tokens; a bound can be checked on every step of a random workload without knowing the schedule.

## S4. Core mechanism

### Refill in integer arithmetic

```java
Bucket refill(Bucket bucket, long now) {
    long elapsed = now - bucket.lastRefill();
    if (elapsed < refillPeriodNanos) {
        return bucket;
    }
    long periods = elapsed / refillPeriodNanos;
    long headroom = capacity - bucket.tokens();
    long periodsToFill = headroom / refillTokens + (headroom % refillTokens == 0 ? 0 : 1);
    if (periods >= periodsToFill) {
        return new Bucket(capacity, now, false);
    }
    return new Bucket(bucket.tokens() + periods * refillTokens,
            bucket.lastRefill() + periods * refillPeriodNanos, false);
}
```

Walk through it with capacity 10, one token per 10 ticks, and the last refill at tick 0.

At tick 25, `elapsed` is 25 and `periods` is 2. The bucket gains two tokens (if there is room) and `lastRefill` moves to 20, not 25. The remaining 5 ticks are not thrown away; they are 5 of the 10 needed for the next token, which the test `thePartialPeriodRemainderIsKeptNotDiscarded` pins: advance 15, spend one token, advance 5 more, and a second token is available. If `lastRefill` jumped to `now` instead, that remainder would be lost on every call, and a caller polling faster than the period would *never* receive a token at all.

### Overflow, handled by reasoning, not by luck

`periods * refillTokens` could overflow if the elapsed time is huge and the refill is large. The code never computes a product that might: it first computes the number of periods needed to fill the bucket (`periodsToFill`, a ceiling division of the headroom by the refill amount). If the elapsed periods reach that number, the result is *saturation*: the bucket becomes full and its clock restarts at `now`. Otherwise `periods` is strictly smaller than `periodsToFill`, so `periods * refillTokens` is strictly smaller than the headroom, which fits in a `long`. The product is evaluated only in the branch where it is provably in range. The JDK's `Math` class has `multiplyExact` and `addExact`, which "throw an ArithmeticException when the results overflow";[^math] this design uses them where overflow is possible at the edge, in the retry hint:

```java
try {
    return Math.multiplyExact(periodsNeeded, refillPeriodNanos) - elapsedInPeriod;
} catch (ArithmeticException tooLarge) {
    return Long.MAX_VALUE;
}
```

A test uses a capacity of `Long.MAX_VALUE` with extreme refill and period values and checks both paths: a long idle saturates at capacity, and an unrepresentable wait is reported as `Long.MAX_VALUE`.

### Time is a difference

`elapsed = now - lastRefill`. The `System.nanoTime` documentation says its value can only be used to measure elapsed time, has an arbitrary origin and may be negative, and is not related to wall-clock time.[^nano] Subtracting two readings is the only meaningful operation, and two's-complement subtraction gives the right answer even if the counter wrapped between them. The test `elapsedTimeSurvivesTheMonotonicTickerWrappingAround` starts a fake ticker at `Long.MAX_VALUE - 5`, advances 12 so the counter becomes negative, and still sees exactly one period credited. If you compared absolute values (is now past last refill plus period?) this case would silently stop refilling.

A *negative* elapsed value, from a ticker that went backwards, is treated as no time passing, because the elapsed value is below one period. The real monotonic clock does not go backwards, but a test double can, and "no time passed" is the conservative reading: tokens neither appear nor vanish (`aTickerThatGoesBackwardsDoesNotCreateOrDestroyTokens`). Contrast the flawed `WallClockBucket` in the `demo` package. It uses wall-clock milliseconds and computes `tokens + (now - last) * tokensPerMilli` with no clamp. When the wall clock steps back one hour, the product is hugely negative; the test asserts the balance falls below minus three million and that half an hour of real time later the bucket is still locked out. One clock adjustment denies a legitimate client for as long as the clock was set back.

### One atomic reference per key

The key table is a `ConcurrentHashMap` from key to an `Entry` that wraps an `AtomicReference` holding a `Bucket`. `tryAcquire` is a compare-and-set loop:

```java
Bucket refilled = refill(current, now);
if (refilled.tokens() >= permits) {
    long clock = refilled.tokens() == capacity ? now : refilled.lastRefill();
    Bucket next = new Bucket(refilled.tokens() - permits, clock, false);
    if (entry.state.compareAndSet(current, next)) {
        return new Decision(true, next.tokens(), 0);
    }
} else {
    return new Decision(false, refilled.tokens(), retryAfter(refilled, permits, now));
}
```

Read the current immutable bucket, compute the refilled and the next state as pure functions, and publish with `compareAndSet`. If another thread changed the state in between, the compare fails and the loop recomputes from the fresh state; no lock is held while computing, and a failed attempt wrote nothing. The `AtomicReference` documentation describes `compareAndSet` as atomically setting the value to the new value if the current value equals the expected one.[^atomicref] Because the state is a single immutable object, a *pair* of fields (tokens and last refill) changes together, which two separate atomics could not guarantee; the [atomics, CAS and retry loops lesson](/java-lld/atomics-cas-and-retry-loops/) covers why.

Two details deserve notice. A **denial writes nothing**: the next call recomputes the same refill from the same state, so denied callers cannot, by hammering, change anything for others. And when a **full bucket** is first consumed, its clock restarts at `now`. A full bucket has no refill debt: its `lastRefill` may be arbitrarily old, and crediting periods against it would over-credit the moment the first token is taken. This is the case a reference-model test caught during development, and the reference model in the test replays the same rule period by period.

### Bounding the key table

Without a bound, an attacker rotating through random keys can grow the table until memory runs out. The limiter reserves a slot with an `AtomicInteger` *before* inserting a new key. When the table is full it tries to evict, and the rule is strict: **only a bucket that would be full at this tick may be evicted**. A full bucket is indistinguishable from a brand-new one, so dropping it loses no information. A partly drained bucket carries consumption history; dropping it and recreating it full would hand the key a reset.

The eviction path sets the `evicted` marker with a compare-and-set, then removes the entry from the map; a thread that sees the marker releases the entry and retries with a fresh one. Releasing is idempotent: whoever actually removes the entry from the map returns its reservation, exactly once. The test `evictionDropsFullBucketsOnlyAndNeverResetsADrainedKey` shows it: a drained key `busy` and a lightly used `idle` fill a two-key table; ten ticks later a newcomer arrives, `idle` is full again and goes, and `busy` still has only one token (not the three a reset would give). When no bucket qualifies, `whenNothingIsEvictableANewKeyFailsClosedUntilABucketRefills` expects `TooManyKeysException`, and after a refill a new key succeeds. This is a deliberate choice of availability for known keys over availability for unknown ones.

### Why not a fixed window?

`FixedWindowCounter` in the same package is included to make the trade-off visible. With a limit of 10 per 100 ticks, 10 requests at tick 99 and 10 more at tick 100 all pass: 20 in two ticks. The bucket with capacity 10 and refill 10 per 100 admits 10, because the second burst finds an empty bucket and no whole period has elapsed. The test `fixedWindowAllowsADoubleBurstAcrossTheBoundaryWhichTheBucketDoesNot` asserts 20 against 10.

## S5. Concurrency and failure

**What the compare-and-set guarantees.** Two threads reading the same bucket compute from the same `current`; at most one of their `compareAndSet` calls succeeds, and the loser retries on the new state. So with no refill, the number of admissions for a key is exactly the capacity however many threads race. That is `exactlyCapacityRequestsAreAdmittedUnderContention`, a `@RepeatedTest(50)`: eight threads released by a barrier make 400 attempts on a 100-token bucket whose period is the largest long (no refill), and exactly 100 must be admitted, never 99 or 101.

**Spinning.** The loop is lock-free, not wait-free: a thread can retry if others keep winning, but each failure means another thread made progress. In `admit`, a thread that finds the reservation counter at its limit may spin briefly with `Thread.onSpinWait()` while a racing insert or a not-yet-released removal settles. The code checks the map's real size before deciding to throw, so a transient overcount does not turn into a spurious rejection. That race was a real bug found by the repeated key-table test during development: a key-bound check rejected a legitimate caller while a concurrent eviction was still releasing its slot.

**A deterministic interleaving.** The one schedule worth forcing is a caller holding a *stale tick*. `aCallerHoldingAStaleTickNeitherCreatesTokensNorRewindsTheBucketClock` wraps the fake ticker so that the first read blocks on a latch after reading tick 0. While that caller is paused, the test advances time to 10 and another caller takes the token earned at tick 10, setting the bucket clock to 10. The paused caller then resumes with its old reading of 0: its elapsed time against the bucket clock is negative, so no refill is credited, and it is denied with an empty bucket. The bucket clock is not rewound, which the test shows by checking that the next token arrives at tick 20. There is no sleep, and every wait is bounded.

**Memory visibility.** State lives in `AtomicReference` objects holding immutable records, so a thread that reads a bucket sees a fully constructed one, with no field that can be observed half-updated.

**Edges.** The ticker is read once per call, so an operation computes against a single instant even if it retries. A bucket evicted *during* a call is detected through the marker and the call retries against a fresh one.

## S6. Tests

All in `TokenBucketLimiterTest`, using a fake ticker:

- **Exact behaviour.** `burstsUpToCapacityThenDeniesWithAnExactRetryHint` checks remaining counts, the denial, a hint of exactly 10, a hint that shrinks to 6 after 4 ticks, and a refill of two tokens per period. `multiPermitRequestsAreAllOrNothingAndValidated` checks that a denied request consumes nothing and that invalid permit counts and parameters are rejected.
- **Remainder.** `thePartialPeriodRemainderIsKeptNotDiscarded`.
- **Reference model with a bound.** `seededWorkloadMatchesTheReferenceModelAndNeverExceedsTheTheoreticalBound`: 5 000 random steps, advancing time by 0 to 7 ticks and requesting 1 to 7 permits, against a period-by-period model, which is a deliberately different algorithm from the closed-form refill. Each step asserts the same decision, that remaining stays in range, and that the cumulative admitted count stays below `capacity + refill * (now / period)`. Seed, step and time are in the message.
- **Overflow and clock.** The huge-limit saturation test, the wraparound test and the backwards-ticker test.
- **Eviction.** The two eviction tests above.
- **Alternatives made visible.** The fixed-window double burst and the wall-clock lockout.
- **Forced interleaving.** The stale-tick test.
- **Two races.** Both `@RepeatedTest(50)` with `@Timeout(30)`: exact-capacity admission, and `keyTableNeverExceedsItsBoundWhileManyKeysRace`, where eight threads hit nine keys against a three-key table with no refill, assert that the tracked count never exceeds three, and require at least one rejection because nine keys cannot fit.

Repetition is within one Maven run.[^junit] A race test shows common interleavings are covered; S5 and the forced test cover the specific one that matters.

## A concrete failure trace

Suppose the limiter used a read-modify-write on two plain fields instead of one atomic reference: first `tokens` is read, then it is written back as `tokens - 1`.

1. A bucket has one token left. Thread A reads `tokens == 1`.
2. Thread B also reads `tokens == 1` before A writes.
3. A writes 0 and returns allowed. B writes 0 and returns allowed.
4. Two requests were admitted against one token. Repeat across many threads and the limiter admits far more than capacity.

This is the lost update from the [race conditions lesson](/java-lld/race-conditions-check-then-act-and-read-modify-write/). The 400-attempts-100-tokens test catches it: with the broken version, admitted counts above 100 appear in some of the 50 repetitions. With the single `compareAndSet` over an immutable bucket it cannot happen, because the second writer's expected value no longer matches.

A second trace, for time: an operator adjusts the wall clock back one hour, and every bucket's elapsed time is negative. Without a clamp the arithmetic drains tokens; with the clamp the bucket waits; with a monotonic source it is unaffected, which is the point of the ticker port in the [clocks as dependencies lesson](/java-lld/clocks-as-dependencies-and-monotonic-time/).

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| Algorithm | Token bucket | Fixed or sliding window | Bounded burst, no boundary doubling, O(1) state |
| Concurrency | Immutable state plus CAS | A lock per key | No lock held while computing; retry cost under contention |
| Refill | Lazy, integer, whole periods | A timer thread, floating point | No background work; exact and testable |
| Full table | Fail closed | Evict oldest, or admit untracked | Eviction must not reset an active key |

**Prompt 1.** When is a lock per key better than compare-and-set on an immutable record?

<details class="tradeoff-answer">
<summary>Answer</summary>

When the update is expensive or has side effects that cannot be repeated. A compare-and-set loop recomputes the new state on every retry: fine for a few comparisons, wasteful if the computation allocates heavily or calls out, and under heavy contention on one key retries burn CPU where a lock would park threads. For a token bucket the computation is tiny and the state is one record, so compare-and-set is a simple lock-free fast path; the choice reverses if you add per-key logging, metrics that must be atomic with the decision, or multi-field policy.

</details>

**Prompt 2.** Why fail closed when the table is full instead of just admitting the request?

<details class="tradeoff-answer">
<summary>Answer</summary>

A flood of distinct active keys is exactly when an attacker or a bug is generating load, and admitting untracked keys is an unbounded bypass. Failing closed protects the backend and the memory bound, at the price that a legitimate new caller may be refused during the flood. A login endpoint should probably fail closed; a read-only public page may prefer to fail open. Make it an explicit policy with a metric. The studio chooses closed and signals it with a distinct exception so callers can map it to a response.

</details>

**Prompt 3.** Should a denied call update the bucket, for example to count abuse?

<details class="tradeoff-answer">
<summary>Answer</summary>

Not in this design. A denial that writes state turns every rejected request into a write, so a limited client can still impose write contention, and it breaks the invariant that the bucket depends only on admitted requests and elapsed time. Abuse counting belongs in a separate counter that does not feed the admission decision. A system that penalises repeated denials with growing back-off makes a different promise and should be a different type.

</details>

**Prompt 4.** Is a per-JVM limiter useful when there are many instances?

<details class="tradeoff-answer">
<summary>Answer</summary>

Yes as a protective local limit, no as a global one. If every instance enforces 100 per second, ten instances allow up to 1 000 in total, split unpredictably by the load balancer. A local limiter protects *this process* at no latency cost. A global quota needs shared state with its own latency, failure and consistency questions; the HLD lessons on [designing a rate limiter](/system/learn/design-a-rate-limiter/) and [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/) walk through those. Often the answer is both.

</details>

## S7. Extensions

1. **Concurrency limiter.** Bound requests *in flight* with a semaphore released on completion; see [blocking queues, semaphores and backpressure](/java-lld/blocking-queues-semaphores-and-backpressure/).
2. **Per-tier rates.** Capacity and refill as a function of the key's plan; the bucket record is unchanged.
3. **Blocking acquire.** Park for a bounded time using the retry hint, handling interruption explicitly; see [interruption, cancellation and timeouts](/java-lld/interruption-cancellation-and-timeouts/).
4. **Cost-based permits.** Heavier requests take more permits; the all-or-nothing rule and the `permits` argument already support it.

## S8. Production boundary

Inside one JVM and one limiter, the tests show a hard admission bound, exact behaviour at boundaries, wrap-safe time, overflow that saturates and a bounded key table. They show nothing about:

- **Several application instances.** Each has its own buckets, so the fleet-wide limit is roughly the sum. A shared limit needs a shared store with atomic operations and its own failure mode: what the limiter does when the store is unreachable is a policy decision, usually fail open to keep the service alive or fail closed to protect a dependency. See [design a rate limiter](/system/learn/design-a-rate-limiter/).
- **Clock realities.** The tick comes from one machine's monotonic clock. Nothing here reasons about drift between machines; see [clocks and causality](/system/learn/clocks-and-causality/).
- **Response protocols.** How a denial is presented to a client, with which status code and headers, is an API contract, covered in [errors and retry contracts](/system/learn/errors-and-retry-contracts/) and not decided by this class. Stripe's write-up recommends showing clear exceptions to users and deciding explicitly between HTTP 429 and HTTP 503.[^stripe]
- **Restarts.** Buckets live in memory; a restart gives every key a full bucket, which may be acceptable for a protective limiter and is not acceptable for a billing quota.
- **Key choice.** The limiter is only as good as its keys. Limiting by client address behind a proxy limits the proxy.

The OS-level view of why a failed compare-and-set is cheap, and when it is not, is in [atomics, memory order and safe publication](/os/atomics-memory-order-and-safe-publication/).

## Exercise: timed cold rerun

Set a 45-minute timer, close this page and the source, and rebuild a per-key token bucket limiter with a fake ticker.

Acceptance criteria:

- Integer lazy refill in whole periods that keeps the leftover fraction, with a test.
- A decision record with remaining tokens and an exact retry hint, and all-or-nothing multi-permit requests.
- An overflow test with extreme parameters and a ticker that starts near the end of the `long` range and wraps.
- A bounded key table that never resets a drained key, with a fail-closed test.
- A seeded reference-model test asserting the admission bound after every step, with the seed in the message.
- One deterministic forced-interleaving test with latches and no `sleep`.
- One `@RepeatedTest(50)` race test with a `@Timeout` asserting an exact admission count.

<details class="knowledge-check">
<summary>Why does the refill clock advance by whole periods instead of jumping to the current tick, and why may only a full bucket be evicted?</summary>

Advancing `lastRefill` by `periods * period` keeps the leftover fraction of a period for the next call; jumping to `now` discards it, so a caller who polls more often than the period would never accumulate enough elapsed time to earn a token, and the real rate would fall below the configured one. The admission bound `capacity + refill * floor(elapsed / period)` stays exact only if no time is lost or invented. Eviction is restricted to buckets that would be full at the current tick because a full bucket carries no history: recreating it gives an identical full bucket, so nothing is forgotten. A drained or partly drained bucket encodes consumption; evicting it would let its key spend a fresh capacity immediately, which an attacker with many keys could exploit to defeat the limit. When nothing qualifies the limiter refuses the new key, because exceeding the memory bound or admitting an untracked key would be the larger harm.

</details>

**Takeaway:** keep the arithmetic in integers and make every edge provable: advance the clock by whole periods, subtract monotonic readings, compute a product only where it is bounded, hold one immutable state per key behind a compare-and-set, and bound the table with an eviction rule that can never give a key tokens back.

Evidence: source in [TokenBucketLimiter.java](/examples/java-lld/src/main/java/lld/cases/ratelimiter/TokenBucketLimiter.java), [FixedWindowCounter.java](/examples/java-lld/src/main/java/lld/cases/ratelimiter/FixedWindowCounter.java) and the deliberately flawed [WallClockBucket.java](/examples/java-lld/src/main/java/lld/cases/ratelimiter/demo/WallClockBucket.java); tests in [TokenBucketLimiterTest.java](/examples/java-lld/src/test/java/lld/cases/ratelimiter/TokenBucketLimiterTest.java). Run `mvn -Dtest='lld.cases.ratelimiter.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 112 invocations, 0 failures, including two `@RepeatedTest(50)` races and one forced-interleaving test. This is the author's own run, not an independent review.

## References

[^stripe]: Stripe Engineering, [Scaling your API with rate limiters](https://stripe.com/blog/rate-limiters): four limiter types in production (a request rate limiter, a concurrent requests limiter, a fleet usage load shedder and a worker utilization load shedder), with the request rate limiter recommended first; the token bucket algorithm gives each user a bucket from which a token is removed on every request while tokens slowly drip back in, rejecting the request when the bucket is empty; a recommendation to show clear exceptions, choosing between HTTP 429 and HTTP 503.
[^math]: Oracle, Java SE 21 API, [`Math`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html): "the methods whose names end with Exact throw an ArithmeticException when the results overflow".
[^nano]: Oracle, Java SE 21 API, [`System.nanoTime`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()): the method can only be used to measure elapsed time and is "not related to any other notion of system or wall-clock time"; the value is nanoseconds since some fixed but arbitrary origin and may be negative; differences spanning more than about 292 years do not compute correctly because of numerical overflow.
[^atomicref]: Oracle, Java SE 21 API, [`AtomicReference`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicReference.html): an object reference that may be updated atomically; `compareAndSet` atomically sets the value to the given update if the current value equals the expected value.
[^junit]: JUnit User Guide, [Repeated Tests](https://docs.junit.org/current/user-guide/#writing-tests-repeated-tests) and [Timeouts](https://docs.junit.org/current/user-guide/#writing-tests-declarative-timeouts): `@RepeatedTest` declares a fixed number of repetitions, each run as its own invocation; `@Timeout` fails a test that exceeds the declared duration.
