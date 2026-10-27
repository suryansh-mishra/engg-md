---
title: "Futures and CompletableFuture composition"
subtitle: "A future is a handle on a result that is not ready yet. Composition is only worth its complexity if you can say which thread runs each stage, where each failure surfaces, and what a timeout does not stop."
description: "Compose a two-leg order pipeline with CompletableFuture on an explicit executor, trace which thread runs each stage, unwrap CompletionException and ExecutionException at the edge, show that orTimeout and cancel leave the work running, and compare the result with a plain blocking version."
readingTime: "18 min"
---

`CompletableFuture` promises to let you describe a computation as a graph of steps instead of a sequence of blocking calls. The promise is real, and so are the costs: the code no longer says which thread runs a step, exceptions arrive wrapped in a type you did not throw, and a timeout is a statement about the *future*, not about the work. This lesson uses one small pipeline, price lookup and stock reservation run concurrently and combined into a receipt, to pin those three costs to executable evidence, and then asks the honest question of whether a blocking version would have been clearer.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/futures-and-completablefuture-composition.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/futures-and-completablefuture-composition.svg" width="960" height="540" loading="lazy" alt="Left: a stage graph where a price stage and a stock stage run on a named executor and join in a combine stage that produces a receipt. Middle: how a failure travels, with a thrown OutOfStockException wrapped in a CompletionException for join, in an ExecutionException for get, and recovered by handle at the edge. Right: timeout versus cancel, where the future completes with TimeoutException or CancellationException while the underlying task keeps running until it finishes by itself." /></a>
  <figcaption>Figure 1. Left: the stage graph and its executor. Middle: one failure, three wrappers. Right: the future stops, the work does not.</figcaption>
</figure>

## A future, and a future you can complete

A plain `Future` is a read-only ticket. Its documentation says the result "can only be retrieved using method get when the computation has completed, blocking if necessary until it is ready", and that after completion "the computation cannot be cancelled."[^future] There is a memory-consistency rule worth knowing: actions taken by the asynchronous computation happen-before actions following the corresponding `Future.get()` in another thread.[^future] That is the guarantee that lets the caller read the result without extra synchronization.

`CompletableFuture` adds two things: you can complete it yourself, and you can attach dependent stages to it. The second is where the design questions start, because a dependent stage is code that will run *later*, on a thread you did not directly choose.

## Which thread runs a stage

The class documentation states the rule exactly. "Actions supplied for dependent completions of non-async methods may be performed by the thread that completes the current CompletableFuture, or by any other caller of a completion method. All async methods without an explicit Executor argument are performed using the ForkJoinPool.commonPool() (unless it does not support a parallelism level of at least two, in which case, a new Thread is created to run each task)."[^cf]

Read that closely. A plain `thenApply` has no executor guarantee at all: it may run on the thread that finished the previous stage, or on the thread that called `thenApply` if the stage had already finished. An `*Async` method without an executor uses the shared common pool, which belongs to the whole JVM. `OrderPipeline` therefore follows one rule, shown in `place`: every asynchronous leg names its executor.

```java
public CompletableFuture<Receipt> place(Order order) {
    CompletableFuture<Long> price = CompletableFuture.supplyAsync(() -> pricing.unitPriceMinor(order.id()), executor);
    CompletableFuture<Boolean> reserved =
            CompletableFuture.supplyAsync(() -> stock.reserve(order.id(), order.quantity()), executor);
    return price.thenCombine(reserved, (unit, ok) -> {
        if (!ok) {
            throw new OutOfStockException(order.id());
        }
        return new Receipt(order.id(), unit * order.quantity(), "PLACED");
    });
}
```

The test `stagesRunOnTheNamedExecutorNotTheCommonPool` records the thread name inside the pricing call and asserts it starts with `orders-`, the name given by the test's thread factory. The combine function is a non-async `thenCombine`, so by the documentation it runs on whichever pool thread finished the second leg; it is short and touches no shared state, which is why that is acceptable. If a stage function were slow, or needed a specific thread, you would reach for `thenCombineAsync(..., executor)` instead.

One caution follows from bounded pools. This is my reasoning from the [executor lesson](/java-lld/executors-bounded-queues-and-rejection/), not a tested claim: a stage that *blocks* waiting for another future that needs a worker from the same bounded pool can occupy every worker while waiting, so the awaited work never runs. The pipeline avoids this by keeping stage functions short and never calling `get` or `join` inside them.

## Composition that waits for the slower leg

`thenCombine` completes only after both inputs complete normally. The test `combinedResultWaitsForTheSlowerLeg` proves the shape without sleeping: the pricing leg counts down a latch when it finishes, the stock leg blocks on a second latch the test owns. The test waits for the first latch, asserts `result.isDone()` is false, then releases the second and checks the total (`10 * 2 = 20`). The test is `@RepeatedTest(50)` and all fifty reruns happen in one Maven execution, each with a fresh pipeline.

The same test class checks the equivalence that justifies the whole exercise. `concurrentCompositionEqualsTheBlockingVersionForEachInput` runs quantities 1 to 4 through both `place` and `placeBlocking` and asserts equal receipts. If the concurrent and sequential versions disagree, the concurrency added a bug rather than speed.

## Where failures go

When a supplier throws, the future completes exceptionally. The `CompletionStage` documentation says what dependents see: "if a stage's computation terminates abruptly with an (unchecked) exception or error, then all dependent stages requiring its completion complete exceptionally as well, with a CompletionException holding the exception as its cause."[^cs] It adds two caveats that matter for a two-leg combine: "If a stage is dependent on both of two stages, and both complete exceptionally, then the CompletionException may correspond to either one of these exceptions", and for an *either* dependency "no guarantees are made about whether the dependent stage completes normally or exceptionally."[^cs] So if both legs fail, which error you report is not determined, and you should not write logic that depends on it.

The blocking accessors differ. "In case of exceptional completion with a CompletionException, methods get() and get(long, TimeUnit) throw an ExecutionException with the same cause as held in the corresponding CompletionException. To simplify usage in most contexts, this class also defines methods join() and getNow(T) that instead throw the CompletionException directly in these cases."[^cf] The test `failuresAreWrappedDifferentlyByGetAndJoinAndUnwrapFindsTheCause` makes the out-of-stock leg fail and asserts exactly that: `get` throws `ExecutionException`, `join` throws `CompletionException`, and the same helper finds the real `OutOfStockException` in both.

```java
public static Throwable unwrap(Throwable failure) {
    Throwable current = failure;
    while ((current instanceof CompletionException || current instanceof ExecutionException)
            && current.getCause() != null) {
        current = current.getCause();
    }
    return current;
}
```

Translate once, at the edge. `placeOrReject` uses `handle`, which the documentation says runs "when this stage completes either normally or exceptionally" with the result and the exception as arguments, and never lets an exception escape from the stage itself:[^cs]

```java
public CompletableFuture<Receipt> placeOrReject(Order order) {
    return place(order).handle((receipt, failure) -> {
        if (failure == null) {
            return receipt;
        }
        return new Receipt(order.id(), 0, "REJECTED: " + unwrap(failure).getMessage());
    });
}
```

The test covers both failure sources, a stock refusal and a pricing service that throws, and expects `REJECTED: out of stock: a` and `REJECTED: price service down` with zero total. `exceptionally` would be the narrower tool when you only want a fallback value; `handle` also sees the success case, which is why it can build the receipt in one place.

## Timeouts and cancellation stop the future, not the work

`orTimeout` "exceptionally completes this CompletableFuture with a TimeoutException if not otherwise completed before the given timeout."[^cf] The documentation also notes that the class "maintains at most one daemon thread for triggering and cancelling actions, not for running them", so the timer does not execute your work and cannot stop it.[^cf] The test `orTimeoutFailsTheFutureButLeavesTheWorkRunning` puts a 20 ms deadline on a stock call blocked on a latch. After `get` throws `ExecutionException` with a `TimeoutException` cause, the test asserts the stock call has not ended, then releases it and confirms it ended without an interrupt.

Cancellation is the same story. The documentation for `cancel` says the `mayInterruptIfRunning` value "has no effect in this implementation because interrupts are not used to control processing", and the class treats cancellation as another exceptional completion: "Method cancel has the same effect as completeExceptionally(new CancellationException())."[^cf] The test `cancelCompletesTheFutureWithCancellationButNeverInterruptsTheComputation` calls `cancel(true)` on a running supplier, sees `CancellationException` from `get`, and verifies the supplier was not interrupted. If the supplier must stop, give it its own cooperative signal, as in the [interruption lesson](/java-lld/interruption-cancellation-and-timeouts/): a flag it checks, or a `Future` from `submit` that the owning pool can interrupt.

## When blocking is clearer

`placeBlocking` computes the same result on the calling thread in a few lines: look up the price, reserve stock, build the receipt, throw on shortage. For a request that needs two calls and has a thread to spare, that is easier to read, debug and test, and its stack trace shows the failure where it happened. Concurrency earns its place when the legs are independent, slow and I/O-bound enough that overlapping them is worth the machinery. This lesson makes no timing claim in either direction: the repository's tests prove equivalence and failure behavior, not speed, and I took no measurements.

## Edge cases

- Passing a `null` function or executor throws `NullPointerException`; the pipeline checks its constructor arguments for the same reason.
- `allOf` completes exceptionally with a `CompletionException` if any input does, but only after all inputs complete, and it returns `Void`: you read each input future yourself.[^cf]
- A callback attached to a future that is already done may run on the attaching thread (the documentation allows "any other caller of a completion method"), so a stage function can execute before the attaching call returns.
- `get()` and `get(timeout)` also throw `InterruptedException`; `join` does not. Choosing `join` for convenience removes a cancellation point from the waiting thread.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| Explicit executor on every `*Async` call | Bounded, named, monitorable threads | One more parameter to thread through |
| Default common pool | No setup | Shared across the JVM; blocking stages can starve unrelated work |
| `handle` at the edge | One place that unwraps and maps failures | Hides failures if it logs nothing |
| `orTimeout` | Callers stop waiting | The work continues and still consumes the pool |
| Blocking sequence | Simple stack traces, easy tests | No overlap of independent slow calls |

## Exercise

Add a third leg, a fraud check, to the pipeline. Acceptance criteria: it runs on the named executor; a rejected fraud check produces a `REJECTED` receipt through `placeOrReject`; the test for it uses latches, not sleeps; and you state, with evidence from the documentation, what happens to the unfinished legs when one fails.

<details class="knowledge-check">
<summary>How would you add the fraud check and what happens to the other legs when it fails?</summary>

Create a third `supplyAsync(..., executor)` and combine it with the first two, for example by combining the first pair and then calling `thenCombine` again, or with `allOf` and reading each input afterwards. A rejection is a thrown exception, such as a `FraudRejectedException`, so `placeOrReject` already maps it: it arrives wrapped in a `CompletionException`, and `unwrap` finds it. The test should hold the other legs on latches the test owns, fail the fraud leg, and assert the failure result without sleeping. The other legs are not cancelled: the documentation describes a failure completing dependent stages exceptionally and says nothing about stopping suppliers already running, and the `orTimeout` and `cancel` tests show running work continues. To stop it you must write cooperative cancellation yourself. If two legs fail, the reported cause may be either, per the `CompletionStage` documentation, so the test must not assert which.

</details>

**Takeaway:** compose with an explicit executor, translate failures once at the edge, treat a timeout or cancel as the future's end and not the work's, and keep the blocking version in mind as the readable baseline.

Evidence: [OrderPipeline.java](/examples/java-lld/src/main/java/lld/m09/futuresandcompletablefuturecomposition/OrderPipeline.java). Run `mvn -Dtest='lld.m09.futuresandcompletablefuturecomposition.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 56 tests, 0 failures; one test is `@RepeatedTest(50)`. Limitations: no performance claim is made; the starvation hazard is reasoned, not reproduced; the timeout test uses a 20 ms deadline against a latch-blocked call, so it asserts only that the call outlives the deadline; `thenCombine` stage-thread behavior is taken from the documentation, not asserted. Related: [blocking queues and backpressure](/java-lld/blocking-queues-semaphores-and-backpressure/) and [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/).

## References

[^future]: JDK 21 API, [`Future`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html): blocking `get`, cancellation rules, and the memory-consistency effect of `Future.get()`.
[^cf]: JDK 21 API, [`CompletableFuture`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html): which thread runs dependent actions, the default async executor, `get` and `join` exceptions, `cancel`, `orTimeout`, the single timer daemon thread, and `allOf`.
[^cs]: JDK 21 API, [`CompletionStage`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletionStage.html): `handle`, `whenComplete` and `exceptionally`, and exceptional completion of dependent stages with a `CompletionException`.
