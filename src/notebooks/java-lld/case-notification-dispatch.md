---
title: "Case: notification dispatch"
subtitle: "Send one message to each enabled channel without letting one slow provider starve the others. Preferences, templates, per-channel bounded lanes, in-memory retry with capped backoff, a bounded dedupe table, visible outcomes and a shutdown that drains."
description: "Build a bounded in-process notification dispatcher in Java 21: a recipient directory and preference rules, plain templates, one bounded lane per channel, all-or-nothing admission under one lock, a retry loop that treats a lost reply as an unknown outcome, a bounded dedupe table with a stated eviction limit, per-channel outcomes with a roll-up, and a draining close. At-least-once, in-process only; no exactly-once claim."
readingTime: "26 min"
---

"Tell the user" looks like the easiest feature in a system. You render a string, call a provider, and move on. The difficulty arrives with the second channel and the first bad afternoon. Email is fast, SMS is slow, push has a provider outage, a request is retried by an impatient caller, a recipient muted marketing last week, and the process is asked to shut down while forty messages are in flight. Each of those is a question the code must answer deliberately, because the default answers are unbounded queues, silent failures and duplicate messages.

This studio builds a bounded Java 21 dispatcher and states its guarantees in terms a reviewer can test. A notification id is **admitted at most once while it is tracked**. Every channel runs on its **own bounded lane**, so a stalled SMS provider cannot delay email. A request that cannot fit on every lane it needs is **rejected as a whole**, with no half-sent work. Failures are **recorded and visible**, never swallowed. Delivery is **at least once from this process**: a provider that accepted a message but whose reply was lost will be asked again. The guarantee is **in-process**. It describes threads sharing one `NotificationDispatcher`, not a durable or distributed service, and the last section says exactly where that stops being enough.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-notification-dispatch.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-notification-dispatch.svg" width="960" height="540" loading="lazy" alt="Three panels and a band. Left: admission under one lock in order: closed check, duplicate check, one permit on every needed lane all or none, room in the bounded tracking table, record and enqueue. Middle: two channel lanes each with a bounded queue and fixed workers, where a slow SMS lane is full while email is untouched. Right: the retry loop with capped backoff and the four channel outcomes. A band separates three claims: admitted once, sent at least once, and delivered to a person, which this process cannot know." /></a>
  <figcaption>Figure 1. Admit once under one lock, bound every lane, and record every outcome. Admitted, attempted and delivered are three different claims.</figcaption>
</figure>

## S0. Scope

In scope: a `NotificationRequest` carrying an id, a recipient id, a category, a plain template and parameters; a recipient directory that supplies addresses, enabled channels and muted categories; three channels (`EMAIL`, `SMS`, `PUSH`), each behind a `ChannelSender` port; template rendering with `{name}` placeholders; retry with exponential backoff capped at a maximum; a dedupe table keyed by notification id; a status query; and `close()`.

Explicit non-goals, each of which the production-boundary section revisits: real providers, delivery receipts or read tracking, persistence across restarts, scheduling a send for later, localisation and rich templates, rate limiting per recipient, and priorities between notifications.

Assumptions stated aloud, as a candidate would at minute two: one process, the recipient directory is fast and read-only from this code's point of view, and a provider call may be slow or may fail in three distinguishable ways (retryable, permanent, or an unexpected runtime error).

## S1. Model

The nouns are small and immutable. `Recipient(id, addresses, enabled, mutedCategories)` copies its collections, so a caller cannot change a recipient after the dispatcher has read it. `NotificationRequest` copies its parameters with `Map.copyOf` and rejects a blank id, recipient or category and a null template in its constructor. `Message(notificationId, channel, address, body, idempotencyKey)` is what a provider receives, and its key is built as the notification id plus a colon plus the lower-case channel name, so `n1` on email is `n1:email`.

Three states are worth naming because the types keep them apart. `ChannelStatus` is `PENDING`, `PROVIDER_ACCEPTED`, `FAILED` or `SKIPPED`. `AggregateStatus` rolls those up into `IN_PROGRESS`, `ALL_ACCEPTED`, `PARTIAL`, `FAILED` or `NOTHING_SENT`. `Admission` is the answer to `submit`: `ACCEPTED`, `DUPLICATE`, `SUPPRESSED`, `UNKNOWN_RECIPIENT`, `REJECTED_BUSY` or `REJECTED_TRACKING_FULL`. The names matter. `PROVIDER_ACCEPTED` says only that the provider took the request; the word "delivered" appears nowhere in the code because this process cannot observe it.

The ownership decision is that the dispatcher owns all mutable state: the lanes, the permits and the tracking table. A `TrackedNotification` is mutable but package-private and guarded by its own monitor, and callers only ever see an immutable `NotificationStatus` snapshot.

## S2. API

The public surface is deliberately three methods and four ports:

```java
public Admission submit(NotificationRequest request)
public Optional<NotificationStatus> status(String notificationId)
public void close()
```

`ChannelSender.send(Message) throws SendException` is the provider port. Its Javadoc is the contract: returning normally means only that the provider **accepted** the request, and a retryable `SendException` may mean the provider never saw the request *or* saw it and the reply was lost, and the caller cannot tell which. `RecipientDirectory`, `Pauser` (the backoff pause, so tests need no sleeping) and `DispatchListener` (told about each final outcome) are the other seams.

Failure is part of the signature. Normal refusals are values, the `Admission` result, because a busy lane is expected load and not a bug. Two things throw: a malformed request, an `IllegalArgumentException` from the request or from `Template.render`, and use after close, an `IllegalStateException`. A rejected request leaves nothing behind, so the caller may retry it later.

## S3. State and invariants

Write these down before any code. Each has an owner and a test.

| Invariant | Enforced by | Checked by |
| --- | --- | --- |
| I1. A tracked id is admitted once | the `tracked` map, read and written only under the `admission` lock | `concurrentSubmissionsOfOneIdAdmitExactlyOnce` |
| I2. A lane never holds more unfinished sends than `workers + queue` | one `Semaphore` per lane; a permit is released only after the outcome is recorded | `aFullLaneRejectsTheWholeRequestAndLeavesNoPartialWork` |
| I3. Admission is all or nothing across channels | `tryAcquire` on every needed lane, releasing all on the first failure | the same test, which also asserts no half-sent email |
| I4. Threads are bounded by configuration | fixed `ThreadPoolExecutor` per lane | `threadsStayBoundedByTheConfiguredLaneSize` |
| I5. Every send ends in a recorded outcome | `Deliverer` returns a `ChannelOutcome` for every path; `run` catches `Throwable` | `exhaustedAndPermanentFailuresAreVisibleNotSwallowed`, `aRuntimeExceptionFromAProviderBecomesAFailureAndTheLaneSurvives` |
| I6. The tracking table is bounded and never forgets unfinished work | `maxTrackedIds`; only a terminal entry may be evicted | `theDedupeTableIsBoundedAndAnEvictedIdCanBeSentAgain`, `whenEveryTrackedNotificationIsStillInProgressNewOnesAreRejected` |
| I7. After `close`, nothing new is admitted and admitted work drains | `closed` flag under the lock, then `shutdown` and a bounded wait | `closeDrainsAcceptedWorkRejectsNewWorkAndIsIdempotent` |

Per channel the lifecycle is `PENDING` to exactly one of `PROVIDER_ACCEPTED` or `FAILED`, or `SKIPPED` from the start. Nothing moves backwards. The aggregate is computed from the channels on demand: any `PENDING` makes it `IN_PROGRESS`; otherwise accepted plus failed gives `PARTIAL`, accepted alone `ALL_ACCEPTED`, failed alone `FAILED`, and neither `NOTHING_SENT`.

## S4. Core mechanism

### Admission is one decision under one lock

Work that cannot affect shared state happens before the lock: the directory lookup, the muted-category check, template rendering and the choice of which channels need sending. A bad template therefore throws before any state exists, which is the test `badTemplatesFailBeforeAnyStateChange`. The decision itself is short, and it calls nothing foreign while holding the lock:

```java
admission.lock();
try {
    if (closed) {
        throw new IllegalStateException("dispatcher is closed");
    }
    if (tracked.containsKey(request.id())) {
        return Admission.DUPLICATE;
    }
    List<Channel> acquired = new ArrayList<>();
    for (Channel channel : toSend.keySet()) {
        if (lanes.get(channel).permits.tryAcquire()) {
            acquired.add(channel);
        } else {
            releaseAll(acquired);
            return Admission.REJECTED_BUSY;
        }
    }
    if (tracked.size() >= maxTracked && !evictEldestTerminal()) {
        releaseAll(acquired);
        return Admission.REJECTED_TRACKING_FULL;
    }
    TrackedNotification record = new TrackedNotification(request.id(), skipped, toSend.keySet());
    tracked.put(request.id(), record);
    ...
```

The order is chosen, not accidental. Duplicates are answered before permits are taken, so a repeated id never consumes capacity. Permits are taken on *every* needed lane before anything is recorded or enqueued, so a failure on the last lane can still be undone completely. The tracking check comes after the permits so that its failure path also releases them. Only when all of that has succeeded is the notification recorded and one task enqueued per lane. If the request needs no channel at all, because the category is muted or the recipient has nothing enabled, it is recorded and answered `SUPPRESSED`: a decision that was made and remembered, which a later repeat of the same id will see as a duplicate.

### One lane per channel, bounded twice

Each `Lane` pairs a `ThreadPoolExecutor` with a `Semaphore`. The executor has `workersPerChannel` threads as both its core and maximum size, an `ArrayBlockingQueue` of capacity `workers + queue`, daemon threads named `notify-email-0` and so on, and prestarted core threads. The Java documentation says a bounded queue helps prevent resource exhaustion but is harder to tune, and that a pool with finite thread and queue limits rejects new tasks when it is saturated.[^tpe] A queue bound alone would therefore surface as a `RejectedExecutionException` at the moment of `execute`, in the middle of admission, with other lanes possibly already enqueued. The semaphore moves the bound to a *precondition* checked under our lock: a task is handed to the executor only after a permit shows there is room, and the capacity equals `workers + queue`, so in this design `execute` is not expected to reject while the dispatcher is open.

The permit has a precise lifetime. It is released in `run` after the outcome is recorded and before the listener is called, so a permit is held while a send is queued, while it runs, and while it backs off, and the count of unfinished work is therefore exact.[^semaphore] A listener that blocks cannot hold a permit hostage.

### The retry loop and the unknown outcome

`Deliverer.deliver` is a plain loop beside the port rather than a wrapper around it. The plan sketched a retry decorator; here the policy needs the attempt count in the outcome and a distinct reason for each kind of failure, and a small loop expresses that more directly. A decorator remains a fine refactoring once a second consumer of the same policy appears.

```java
while (true) {
    attempt++;
    try {
        sender.send(message);
        return ChannelOutcome.accepted(message.channel(), attempt);
    } catch (SendException e) {
        if (!e.retryable()) {
            return ChannelOutcome.failed(message.channel(), attempt, "permanent failure: " + e.getMessage());
        }
        if (attempt >= policy.maxAttempts()) {
            return ChannelOutcome.failed(message.channel(), attempt,
                    "gave up after " + attempt + " attempts: " + e.getMessage());
        }
    } catch (RuntimeException e) {
        return ChannelOutcome.failed(message.channel(), attempt, "unexpected failure: " + e);
    }
    try {
        pauser.pause(backoff);
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return ChannelOutcome.failed(message.channel(), attempt, "interrupted during backoff");
    }
    backoff = policy.nextBackoff(backoff);
}
```

Three decisions are visible. A **permanent** failure is never retried, because repeating a request the provider rejected as invalid only wastes a worker. A **retryable** failure is retried up to `maxAttempts`, with pauses that double from the initial value and stop growing at the maximum; with `RetryPolicy(4, 100, 150)` the recorded pauses are 100, 150 and 150, which is exactly what the test asserts. An **unexpected** `RuntimeException` becomes a recorded failure instead of killing the worker, and an interrupt during a pause restores the interrupt flag and stops retrying, so shutdown is not postponed by a sleeping worker.

The most important sentence is in the Javadoc of the port: a retryable failure cannot distinguish "never arrived" from "arrived, reply lost". Retrying is therefore the only safe-looking option, and it is also the source of duplicates. The `Message.idempotencyKey` is stable across every attempt for one notification and channel, so a provider that honors it can suppress the duplicate. The key is a request to the provider, not a guarantee from us.

### Recording and shutdown

`run` catches `Throwable`, turns anything unexpected into a failed outcome, records it on the `TrackedNotification` under its own monitor, releases the permit, then calls the listener, and finally rethrows an `Error` so that a truly fatal condition is not hidden. `close` sets `closed` under the lock so no new admission can succeed, calls `shutdown` on every lane so queued and running sends complete, waits up to ten seconds per lane, and only then calls `shutdownNow`, which interrupts stragglers. The documented semantics of those two calls are exactly this split: `shutdown` lets previously submitted tasks execute while refusing new ones, and `shutdownNow` attempts to stop active work and drains the queue.[^tpe] Calling `close` twice is harmless.

## S5. Concurrency and failure

Shared state is the `tracked` map, the `closed` flag and the permits. The map and the flag are guarded by the single `admission` lock. The permits are `Semaphore`s, whose release happens-before a later successful acquire.[^semaphore] Each `TrackedNotification` is guarded by its own monitor, and `status` takes the admission lock only for the map lookup, never while building the snapshot.

The race that matters is two callers submitting the same id. Without the lock, both could pass a check-then-act on `tracked.containsKey`, both could take permits, and the person would receive two messages. With the lock, the second caller always sees the first caller's record. The test starts eight threads on a `CyclicBarrier`, repeats fifty times, and requires exactly one `ACCEPTED`, seven `DUPLICATE`, and one send per channel.

The failure that matters is the lost reply. The provider accepts the message, the network drops the response, and the dispatcher sees a retryable error. It will send again. The test `anAcceptedThenLostReplyIsRetriedAndDuplicatesUnlessTheProviderHonorsTheKey` scripts exactly that and shows two attempts in both cases: one user delivery when the provider honors the key, two when it does not.

## A concrete failure trace

Suppose the dispatcher used one shared queue for all channels with 4 workers, and an SMS provider that stalls. Trace it:

1. Four SMS sends are accepted onto the shared queue; all four workers block inside the SMS provider.
2. Email sends for new notifications queue behind them. Nothing is wrong with the email provider, yet no email leaves.
3. Callers keep submitting. The queue fills, or if it is unbounded, memory grows with every request and nobody is told.

The fix is the structure in the figure: one lane per channel, each with its own workers, queue and permits. The test `aSlowChannelDoesNotDelayTheOthersAndTheStatusShowsPartialProgress` blocks SMS, then shows the email outcome is recorded and the status is `IN_PROGRESS` with email `PROVIDER_ACCEPTED` and SMS `PENDING`. A related trace is a request that needs both lanes when SMS is full. Admitting the email half would send a notification the system then reports as rejected; the all-or-nothing permits make `n3` return `REJECTED_BUSY` with no trace in `status` and no email attempt, and `n4`, which needs only email, still succeeds.

## Trade-offs, with the answers hidden

| Decision | Chosen here | Alternative | The deciding fact |
| --- | --- | --- | --- |
| Delivery semantics | Retry, so at least once | Send once, never retry | A lost notification is usually worse than a repeated one |
| Where retries live | In memory on the lane worker | A persisted queue | Persistence adds a store and a recovery path |
| Slow channel | Separate bounded lanes | One shared pool | A shared pool lets one provider starve the rest |
| Overload | Reject the whole request | Admit the lanes that have room | A half-admitted request is hard to report and retry |
| Dedupe memory | Bounded table with eviction | Remember every id | An unbounded table is a slow memory leak |

**Prompt 1.** At-least-once or at-most-once?

<details class="tradeoff-answer">
<summary>Answer</summary>

It depends on what a duplicate costs against what a loss costs. A password-reset code or a payment alert is worse lost than repeated, so retry and accept the occasional duplicate; the design then reduces the duplicates with a stable idempotency key that the provider may honor. A marketing blast to a million people may prefer at most once, because a duplicate annoys and a loss is invisible. Neither choice yields exactly once: after a lost reply the sender cannot know whether the message arrived. The studio chooses at least once, makes the key stable across attempts, and states plainly that the key helps only if the provider honors it, which `anAcceptedThenLostReplyIsRetriedAndDuplicatesUnlessTheProviderHonorsTheKey` shows in both directions.

</details>

**Prompt 2.** Retry in memory or from a persisted queue?

<details class="tradeoff-answer">
<summary>Answer</summary>

In memory is correct while a lost notification on a crash is tolerable and the retry window is seconds: there is no store, no recovery path and no second source of truth. The cost is complete: a process restart forgets every pending retry and every dedupe record, so work in flight is lost and an old id can be sent again. Persist the intent, ideally in the same transaction as the business change that caused it, when the notification must survive a crash or when retries last minutes or hours. That is the outbox shape described in the [dedupe and outbox lesson](/java-lld/dedupe-outbox-and-side-effects/) and the [HLD notification design](/system/learn/design-a-notification-system/). It is a boundary decision, not an upgrade to the retry loop.

</details>

**Prompt 3.** One channel is slow. How is the rest protected?

<details class="tradeoff-answer">
<summary>Answer</summary>

By isolating the resource that can be exhausted. A shared pool has one failure domain, so a single blocked provider can occupy every worker. A lane per channel gives each provider its own workers, its own queue and its own permit count, so SMS can be completely full while email continues. The price is more threads in total, sizing each lane separately, and the possibility that a slow lane rejects requests that need it. Rejection, not unbounded queueing, is the right response, because it tells the caller about overload while there is still time to react. See [executors, bounded queues and rejection](/java-lld/executors-bounded-queues-and-rejection/) and the [networking view of backpressure](/networking/backpressure-and-bounded-concurrency/).

</details>

**Prompt 4.** The dedupe table is bounded, so an old id can be forgotten. Is that acceptable?

<details class="tradeoff-answer">
<summary>Answer</summary>

It is acceptable only as a stated limit. A table that remembers every id grows forever; a table that forgets finished entries oldest first stays within `maxTrackedIds` and still never forgets work that is in progress, because only a terminal entry can be evicted. The consequence is real and tested: after `a`, `b`, `c` with a bound of two, `a` is gone and can be admitted again. That is fine when duplicates arrive within seconds, as with a caller's timeout retry, and wrong when a duplicate may arrive a day later. For that case the dedupe must move to a durable store with an expiry policy, the same trade made by public APIs that keep an idempotency key for a limited time.[^idem] And if every tracked id is still in progress, the dispatcher refuses new work with `REJECTED_TRACKING_FULL` instead of forgetting something unfinished.

</details>

**Prompt 5.** Should `submit` wait for the notification to be sent?

<details class="tradeoff-answer">
<summary>Answer</summary>

No. Waiting ties the caller's latency to the slowest provider and the full retry budget, and it hides the interesting part: partial success. `submit` answers one question quickly, whether the request was admitted, and `status` answers the other one on demand. A synchronous variant is a thin wrapper that polls status or uses the listener, and is justified only for an interactive flow that genuinely must show a result.

</details>

## S6. Tests

The tests run against a scripted `FakeProvider` with steps such as success, retryable failure, permanent failure, accept-then-fail, runtime failure and block, plus latches so a test can wait for a provider to be inside a call. The pauser records requested pauses instead of sleeping, and the listener feeds a queue that tests wait on, so no assertion depends on timing. The class carries `@Timeout(60)` so a hang fails instead of freezing the build, and `NotificationDispatcherTest` runs 70 invocations, counting the four rows of the template table and the fifty repetitions of the race.

The tests were chosen to pin invariants, not to chase coverage. The fan-out test checks the rendered body, the address and the keys `n1:email` and `n1:sms`. The preference test proves a muted category and a recipient with nothing enabled are `SUPPRESSED` and that an unknown recipient is not recorded at all. The retry tests pin the pause sequence, the exhausted and permanent reasons, the interrupt flag and the surviving lane. The bound tests pin rejection, eviction and thread names. A useful self-check: if the duplicate check moved below the permit loop, a repeated id arriving while a lane is full would be answered `REJECTED_BUSY` instead of `DUPLICATE`. No existing test repeats an id while a lane is full (the full-lane test uses four distinct ids), so the suite would not notice. That is a gap, and it is worth closing with one test.

## S7. Extensions

Each extension names what it changes.

- **Priorities.** A priority queue per lane changes the lane's queue type and the fairness story; with a bounded array queue there is no ordering beyond arrival.
- **Scheduled sends.** A "send at 9:00" field belongs to a scheduler in front of `submit`, like the one in the [job scheduler studio](/java-lld/case-job-scheduler/), so that the dispatcher keeps one job.
- **Per-recipient rate limits.** A limiter in front of admission, as in the [rate limiter studio](/java-lld/case-rate-limiter/), changes `submit` to return a new refusal.
- **A new channel.** An enum constant and one `ChannelSender`; this is the extension the design is shaped for.
- **Jitter in backoff.** `RetryPolicy` gains a randomised pause; the test must then control the randomness.
- **A persisted outbox.** Changes the meaning of `ACCEPTED` to "durably recorded" and moves dedupe and retry out of memory.

## S8. Production boundary

Say these aloud in the final minutes of a mock. Everything here is in memory: a restart forgets pending retries, outcomes and dedupe records, so a notification admitted a second before a crash may never be sent, and one sent before the crash may be sent again. `PROVIDER_ACCEPTED` is not delivery; a real system needs provider callbacks or receipts to learn more, and even then it learns it later and not always. The idempotency key prevents duplicates only where a provider implements it, and the key must stay unique to one logical request. The tracking table is bounded, so deduplication is time-limited. Across several instances each has its own table, so the same id may be sent by two of them; a shared store or a partition by id is required. Nothing here claims exactly-once delivery, and a design that does should be asked which component remembers the message after a crash.

The production-grade counterparts are covered elsewhere: a durable outbox in [dedupe, outbox and side effects](/java-lld/dedupe-outbox-and-side-effects/) and [crash recovery](/java-lld/crash-recovery-and-partial-failure-in-lld/), the HLD views of [notification systems](/system/learn/design-a-notification-system/), [retry budgets and dead letters](/system/learn/retry-budgets-and-dead-letters/) and [idempotent consumers](/system/learn/idempotent-consumers/), and [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/).

## Exercise: timed cold rerun

Set a 60-minute timer, close this page and the source, and rebuild a dispatcher with two channels from the ports up.

Acceptance criteria:

- A `ChannelSender` port whose Javadoc states that a normal return means only provider acceptance and that a retryable failure may hide an accepted request.
- One bounded lane per channel with fixed workers, a bounded queue and a permit count, and a test that a full lane does not delay the other.
- All-or-nothing admission, with a test that a rejected request leaves no recorded status and no attempt on any lane.
- A stable idempotency key per notification and channel and a scripted provider that accepts then fails, showing duplicates with a naive provider and none with one that honors the key.
- Retry with doubling backoff capped at a maximum, a pauser seam, and tests for the exact pause sequence, a permanent failure and an interrupt during a pause.
- A duplicate id answered `DUPLICATE`, a `@RepeatedTest(50)` race with several threads on one id, and a `@Timeout`.
- A bounded dedupe table with a test of eviction and a stated limitation, and rejection when every tracked entry is in progress.
- A draining `close` that is idempotent and rejects later submissions.
- Three production-boundary sentences, none of which claims exactly-once delivery.

<details class="knowledge-check">
<summary>A provider accepts a message but the reply is lost. What does the dispatcher do, what does the person receive, and what would change that?</summary>

The dispatcher sees a retryable `SendException`, cannot tell that the provider already accepted the request, pauses and sends again, so the provider receives two requests carrying the same idempotency key. If the provider honors the key, it recognises the second request and sends one message; the person receives one, and the outcome is `PROVIDER_ACCEPTED` after two attempts. If it does not, the person receives two. The design never reports "delivered", because acceptance by a provider is all it can observe. What would change it is not a cleverer loop in this class: it is a provider that deduplicates by key, or a durable record of what was sent that survives a crash, and even then the sender can only reduce, not eliminate, the uncertainty.

</details>

**Takeaway:** keep the bounded resource per channel, decide admission once under one lock, and take every permit before recording anything. Retry what may succeed, treat a lost reply as an unknown outcome and pass a stable key to the provider, record every failure, and say aloud that this is at-least-once, in-process delivery with a limited memory of what it has seen.

Evidence: source in [NotificationDispatcher.java](/examples/java-lld/src/main/java/lld/cases/notifications/NotificationDispatcher.java), [Deliverer.java](/examples/java-lld/src/main/java/lld/cases/notifications/Deliverer.java), [TrackedNotification.java](/examples/java-lld/src/main/java/lld/cases/notifications/TrackedNotification.java), [NotificationStatus.java](/examples/java-lld/src/main/java/lld/cases/notifications/NotificationStatus.java) and [ChannelSender.java](/examples/java-lld/src/main/java/lld/cases/notifications/ChannelSender.java); tests in [NotificationDispatcherTest.java](/examples/java-lld/src/test/java/lld/cases/notifications/NotificationDispatcherTest.java) with the scripted [FakeProvider.java](/examples/java-lld/src/test/java/lld/cases/notifications/FakeProvider.java). Run `mvn -Dtest='lld.cases.notifications.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 70 invocations, 0 failures, including one `@RepeatedTest(50)` race. This is the author's own run, not an independent review.

## References

[^tpe]: Oracle, Java SE 21 API, [`ThreadPoolExecutor`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html): any `BlockingQueue` may hold submitted tasks; with `corePoolSize` or more threads running the executor prefers queuing; a bounded queue helps prevent resource exhaustion but can be harder to tune; new tasks are rejected when the executor is shut down or when both maximum threads and queue are finite and saturated; core threads can be started ahead of tasks with `prestartAllCoreThreads()`; `shutdown()` runs previously submitted tasks and accepts no new ones without waiting, and `shutdownNow()` attempts to stop active tasks and drains the queue, interrupting through `Thread.interrupt()`, with no guarantee beyond a best effort.
[^semaphore]: Oracle, Java SE 21 API, [`Semaphore`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Semaphore.html): semaphores are often used to restrict the number of threads that can access a physical or logical resource, and actions in a thread before a `release` happen-before actions following a successful `acquire` in another thread.
[^idem]: Stripe, API Reference, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests): a client-generated idempotency key lets a request be retried after a connection error without performing the operation twice; for API v1, saved results are for keys that can be pruned after at least 24 hours, and a reused key after pruning generates a new request. See also the IETF Internet-Draft [The Idempotency-Key HTTP Header Field](https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/) (draft, work in progress): the key must be unique, must not be reused with a different payload, and the resource may expire keys under a published policy.
