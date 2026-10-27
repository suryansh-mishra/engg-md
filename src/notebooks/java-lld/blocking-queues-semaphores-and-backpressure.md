---
title: "Blocking queues, semaphores and backpressure"
subtitle: "A bounded queue turns overload into a visible, timed 'no'. Pair it with permits that cap concurrency, a shutdown protocol the queue does not provide itself, and tests in which every wait has a deadline."
description: "Build a bounded worker pipeline on ArrayBlockingQueue with timed offers, poison-pill shutdown and interruptible producers, cap concurrency with a Semaphore released in finally, and test both without sleep-based coordination."
readingTime: "15 min"
---

When producers outrun consumers, something has to give. An unbounded queue gives memory: the backlog grows silently until the process dies, and by then latency has been terrible for a long time. A bounded queue moves the decision to the producer at the moment of overload: block, wait a while, or be told no. That decision is *backpressure*, and the JDK gives you the pieces (`BlockingQueue` for the hand-off, `Semaphore` for a cap on concurrent work), but not the policy and, notably, not the shutdown protocol. This lesson builds a small pipeline and a limiter, and tests them so that a wrong implementation fails fast instead of hanging.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/blocking-queues-semaphores-and-backpressure.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/blocking-queues-semaphores-and-backpressure.svg" width="960" height="540" loading="lazy" alt="Left: producers feeding a bounded queue of capacity two with one busy worker; the fourth offer returns false after its timeout. Middle: shutdown by poison pills, one per worker, queued behind the real items, with leftover items returned to the caller. Right: a semaphore with three permits, nine tasks, acquire before the task and release in finally, with the observed maximum equal to three." /></a>
  <figcaption>Figure 1. Left: a full bounded queue answers a timed offer with false. Middle: one poison pill per worker, behind the real items. Right: three permits, nine tasks, permits released in finally.</figcaption>
</figure>

## The hand-off: a bounded queue

`BlockingQueue` is "a Queue that additionally supports operations that wait for the queue to become non-empty when retrieving an element, and wait for space to become available in the queue when storing an element."[^bq] Its methods come in four forms: throw an exception, return a special value, block indefinitely, or block "for only a given maximum time limit before giving up."[^bq] The last form is the one worth building on. `ArrayBlockingQueue` is "a bounded blocking queue backed by an array" and "a classic 'bounded buffer'"; once created, "the capacity cannot be changed", and an attempt to put into a full queue blocks.[^abq] A queue "without any intrinsic capacity constraints always reports a remaining capacity of `Integer.MAX_VALUE`", which is how you recognise an unbounded one.[^bq]

`BoundedPipeline` wraps one `ArrayBlockingQueue` and a fixed number of named daemon worker threads:

```java
public boolean offer(T item, long timeout, TimeUnit unit) throws InterruptedException {
    Objects.requireNonNull(item, "item");
    if (!accepting) {
        return false;
    }
    return queue.offer(item, timeout, unit);
}
```

`false` means "the queue stayed full for the whole timeout, or the pipeline is closed." The caller owns the policy: retry, shed the request, or fail the user. That is the whole point. A pipeline that quietly blocked forever would hide overload in thread stacks; one that returned `false` is something you can count, alert on and test.

The test `fullQueueTurnsIntoAFalseOfferInsteadOfUnboundedGrowth` forces the overload deterministically instead of by timing. Capacity is 2 and there is one worker whose handler blocks on a latch:

1. Offer item 1; wait on a latch until the handler has *entered*, so the worker has taken it off the queue.
2. Offer items 2 and 3. The queue is now full: `remainingCapacity()` is 0.
3. `offer(4, 10, MILLISECONDS)` returns `false`, and `queued()` is still 2.
4. In `finally`, release the handler and `close` the pipeline.

The latch is what makes this reliable; no `sleep` guesses when the worker has started. The 10 ms timeout in step 3 is the only timing involved, and it can only make the test wait, not change its result, because the queue stays full until the test releases the handler. The test runs as `@RepeatedTest(50)` in a single Maven execution, with a 20-second `@Timeout` as a backstop.

## Visibility, and what the queue promises

The queue's memory-consistency rule is what makes the items safe to hand over: "actions in a thread prior to placing an object into a BlockingQueue happen-before actions subsequent to the access or removal of that element from the BlockingQueue in another thread."[^bq] A producer can fill in a plain, non-thread-safe object, offer it, and the worker that takes it sees the fields. Do not keep mutating the object after the offer. The happens-before edge covers what was written *before* placing it, and a later write is a data race with whatever the worker reads (see the [memory model lesson](/java-lld/the-java-memory-model-in-practice/)).

Also note what is *not* atomic. The documentation says implementations are thread-safe and "all queuing methods achieve their effects atomically using internal locks or other forms of concurrency control", but "the bulk Collection operations `addAll`, `containsAll`, `retainAll` and `removeAll` are not necessarily performed atomically unless specified otherwise."[^bq] `queued()` in this pipeline is `queue.size()`, a number that may be stale by the time you read it. The tests use it only at moments where the state is forced.

## Shutdown: the queue has no close

`BlockingQueue` "does not intrinsically support any kind of 'close' or 'shutdown' operation to indicate that no more items will be added", and "a common tactic is for producers to insert special end-of-stream or poison objects."[^bq] `BoundedPipeline.close` follows that tactic:

```java
accepting = false;
long deadline = System.nanoTime() + unit.toNanos(timeout);
for (int i = 0; i < workers.size(); i++) {
    long left = deadline - System.nanoTime();
    if (!queue.offer(POISON, Math.max(left, 0L), TimeUnit.NANOSECONDS)) {
        throw new IllegalStateException("workers did not drain in time");
    }
}
```

One pill per worker. Pills are enqueued *behind* everything already queued, so the workers drain the real backlog first (FIFO order), and each worker stops when it takes a pill. `close` then joins every worker against the same overall deadline and throws if one is still alive, so a stuck handler becomes a failure, not a hang. Whatever remains in the queue after every worker has stopped is returned to the caller as "leftover", never silently dropped. When does leftover exist? `accepting` is checked before `queue.offer`, so a producer that passed the check just before `close` can enqueue behind the pills. The contract therefore reads: call `close` after producers have finished; if you did not, you get the stragglers back. The test `closeStopsWorkersRejectsLaterOffersAndCountsHandlerFailures` checks the normal case: empty leftover, later `offer` returning `false`.

Handler failures are handled deliberately. A `RuntimeException` from the handler is counted and the worker keeps going, so one bad item cannot silently shrink the pool. The test sends three items, makes item 2 throw, and expects exactly one counted failure. The limit is that only `RuntimeException` is caught here; an `Error` would end that worker thread, and `close` would then fail with "worker did not stop" or time out, which is loud rather than silent but still a failure to design for.

## Interruption while blocked

A producer waiting for space is a blocked thread, and it must stay cancellable. In `producerBlockedOnAFullQueueIsInterruptible` the queue holds one item, the worker is busy, and the producer calls `offer(3, 30, SECONDS)`. The test interrupts it and joins with a 5-second bound, then asserts the producer is dead and that it received `InterruptedException`. The 30-second offer timeout is never waited out, because the interrupt ends the wait early, which is the documented behavior of interruptible blocking methods (see the [interruption lesson](/java-lld/interruption-cancellation-and-timeouts/)). I deliberately do not coordinate the interrupt with sleeps: a latch says the producer thread has started, and whether the interrupt lands just before or during the blocking call, an interruptible acquire is expected to throw (author reasoning, not a quoted guarantee; the test does not distinguish the two orders). The worker, for its part, restores the flag and returns when `take()` is interrupted; it never swallows the interrupt.

## Semaphores: a cap on concurrency

A bounded queue limits how much *waits*; it does not limit how much *runs*. For that, "semaphores are often used to restrict the number of threads" that access a physical or logical resource.[^sem] `ConcurrencyLimiter` wraps `acquire` and `release` around a task:

```java
public <T> T run(Callable<T> task) throws Exception {
    permits.acquire();
    return runHoldingPermit(task);
}

private <T> T runHoldingPermit(Callable<T> task) throws Exception {
    try {
        int now = inFlight.incrementAndGet();
        maxObserved.accumulateAndGet(now, Math::max);
        try {
            return task.call();
        } finally {
            inFlight.decrementAndGet();
        }
    } finally {
        permits.release();
    }
}
```

Two properties matter. First, `release` is in `finally`, so a failing task cannot leak a permit; the test runs a task that throws and asserts `availablePermits()` is back to 1. Second, `acquire` is *outside* the `try`. If acquisition is interrupted, no permit was taken, so nothing must be released. Putting `acquire` inside the `try` with a `finally` release would hand back a permit the thread never held. The reason this is a concern at all is that "there is no requirement that a thread that releases a permit must have acquired that permit by calling acquire(). Correct usage of a semaphore is established by programming convention in the application."[^sem] The semaphore will not catch an unmatched release; it will just quietly raise your limit.

The memory rule is the same shape as the queue's: "actions in a thread prior to calling a 'release' method such as release() happen-before actions following a successful 'acquire' method such as acquire() in another thread."[^sem] `tryRun` is the backpressure form, returning an empty `Optional` if no permit arrives within the timeout. The test holds the only permit in another thread behind a latch, calls `tryRun` with 20 ms, and gets an empty result, which is deterministic because the permit stays held until the test releases it.

The limit test proves two things with one barrier. Nine tasks are submitted to a pool of nine threads; each, once it holds a permit, waits at a 3-party `CyclicBarrier` (5-second bound) before returning. The barrier can trip only when three tasks are inside at once, so success proves the limit is *reached*, and the assertion `maxObserved() == 3` proves it is *never exceeded*. Afterwards all three permits are back. Fifty repetitions, one Maven run.

## Edge cases and fairness

- Fairness is a choice, not a default: `ArrayBlockingQueue`'s waiting-thread ordering "is not guaranteed" by default, and a fair queue "grants threads access in FIFO order"; the documentation adds that "fairness generally decreases throughput but reduces variability and avoids starvation."[^abq] A semaphore likewise permits "barging" unless constructed fair.[^sem] Neither is measured here.
- A queue that is bounded but whose producers all hold locks the consumers need can still deadlock; bounds change *when* it happens, not whether.
- `Executors.newFixedThreadPool` brings an effectively unbounded queue, the opposite of what this lesson builds; the [executors lesson](/java-lld/executors-bounded-queues-and-rejection/) covers the bounded alternative.

| Mechanism | What it bounds | On overload | Main risk |
| --- | --- | --- | --- |
| Unbounded queue | Nothing | Memory grows, latency grows | Out-of-memory long after the real fault |
| Bounded queue, blocking `put` | Waiting items | Producer blocks, possibly forever | Hidden stall; needs interruption |
| Bounded queue, timed `offer` | Waiting items | Caller gets `false` and decides | Caller must handle the refusal |
| `Semaphore` | Concurrent work | Caller waits or `tryAcquire` fails | Unmatched release raises the cap |

## Exercise

Extend `BoundedPipeline` with a `submit` that retries a refused offer up to three times with a total 200 ms budget and otherwise reports failure. Acceptance criteria: it never waits beyond the budget, even when interrupted; no `sleep`; and a test shows that against a full queue it returns failure in bounded time. Then explain what is wrong with retrying forever.

<details class="knowledge-check">
<summary>How should the retry be budgeted, and why not retry forever?</summary>

Compute one deadline up front with `System.nanoTime()`, and on each attempt pass the remaining time to `offer`, so total waiting is bounded by the budget whatever the number of attempts; let `InterruptedException` propagate (or restore the flag and return failure) rather than swallowing it. The test mirrors the full-queue test: hold the worker with a latch, fill the queue, call `submit`, assert it returns failure, and assert the elapsed time is within a generous multiple of the budget as a diagnostic, not as the correctness check (the real check is the `false` result). Retrying forever makes backpressure disappear: the producer becomes a hidden unbounded queue of its own, holding memory and threads while the system is overloaded, and refusals never reach the caller who could shed load. A bounded retry that ends in an explicit failure keeps the refusal visible.

</details>

**Takeaway:** make overload an explicit, timed answer with a bounded queue, cap running work with permits released in `finally`, give shutdown a protocol of your own, and give every wait in the tests a deadline.

Evidence: [BoundedPipeline.java](/examples/java-lld/src/main/java/lld/m08/blockingqueuessemaphoresandbackpressure/BoundedPipeline.java) and [ConcurrencyLimiter.java](/examples/java-lld/src/main/java/lld/m08/blockingqueuessemaphoresandbackpressure/ConcurrencyLimiter.java). Run `mvn -Dtest='lld.m08.blockingqueuessemaphoresandbackpressure.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 154 tests, 0 failures; three tests are `@RepeatedTest(50)`. Limitations: the `Error`-in-handler path is not tested; the interrupt-before-offer ordering is reasoned, not quoted; no throughput or fairness measurement was taken. Related: the OS view in [semaphores and resource limits](/os/semaphores-and-resource-limits/) and [condition variables and bounded queues](/os/condition-variables-and-bounded-queues/), and the network view in [backpressure and bounded concurrency](/networking/backpressure-and-bounded-concurrency/).

## References

[^bq]: JDK 21 API, [`BlockingQueue`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/BlockingQueue.html): the four method forms including timed `offer`; capacity bound and `remainingCapacity`; atomic queuing methods and non-atomic bulk operations; no close or shutdown, with poison objects as a common tactic; happens-before from placing an element to removing it.
[^abq]: JDK 21 API, [`ArrayBlockingQueue`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ArrayBlockingQueue.html): bounded, array-backed, FIFO, fixed capacity, blocks when full; optional fairness policy, off by default, which "generally decreases throughput but reduces variability and avoids starvation".
[^sem]: JDK 21 API, [`Semaphore`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Semaphore.html): restricting access to a resource; no requirement that the releasing thread acquired the permit; release happens-before a later successful acquire; barging unless fair; timed `tryAcquire`.
