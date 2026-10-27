---
title: "Observer and event listeners"
subtitle: "Let a publisher notify subscribers it does not know, then decide who runs, in what order, on which thread, what happens when one fails and who ever lets go."
description: "Build an event bus for stock changes whose delivery contract is explicit: ordering, failure isolation, snapshot semantics, bounded re-entrancy and cancellable subscriptions, and compare it with the naive list-and-loop version that breaks in three ways."
readingTime: "14 min"
---

The **Observer** pattern lets one object, the *publisher*, tell any number of other objects, the *subscribers* or *listeners*, that something happened, without knowing who they are. Refactoring.Guru describes it as a subscription mechanism: the publisher stores a list of subscriber references and offers methods to add and remove them.[^rg] That description is accurate and also the reason the pattern goes wrong. A list of callbacks looks trivial, but it silently decides five things: in what order listeners run, on which thread, what happens if one throws, what happens if a listener changes the list while it is being walked, and when a listener is ever removed. This lesson builds a small `EventBus` where each of those has a written answer, and shows the naive version failing at three of them.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/observer-and-event-listeners.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/observer-and-event-listeners.svg" width="960" height="540" loading="lazy" alt="An Inventory publishing a StockChanged event to an EventBus which snapshots its listeners and delivers in order to a log, a failing listener and an alert, with the failure recorded in a Delivery result and the remaining listeners still running." /></a>
  <figcaption>Figure 1. Delivery contract: snapshot at publish, subscription order, per-listener failure capture and a cancellable handle, all on the publisher's thread.</figcaption>
</figure>

## The domain and the publisher

An `Inventory` tracks stock by SKU. When stock changes, other parts of the system care: a low-stock alert, an audit trail, a dashboard. The inventory should not import any of them. It publishes a `StockChanged(sku, previous, onHand)` record, and the event carries the data listeners need so they never call back into the publisher:

```java
public Delivery<StockChanged> adjust(String sku, int delta) {
    StockChanged event;
    synchronized (this) {
        int previous = stock.getOrDefault(sku, 0);
        int next = previous + delta;
        if (next < 0) {
            throw new IllegalArgumentException("stock for " + sku + " would be " + next);
        }
        stock.put(sku, next);
        event = new StockChanged(sku, previous, next);
    }
    return bus.publish(event);
}
```

The state change happens under the lock and the publication happens after the lock is released. Calling unknown code while holding a lock is an invitation to deadlock: a listener might wait on another thread that needs the same lock. The cost is that two threads can publish their events slightly out of the order in which the state changed, so the event holds both `previous` and `onHand` and a consumer can detect a gap. Systems that need a strict global order need more than an in-memory bus.

## The bus and its delivery contract

```java
public Delivery<E> publish(E event) {
    ...
    for (Registration r : registrations) {          // CopyOnWriteArrayList: snapshot iterator
        if (!r.active.get()) {
            continue;                                // cancelled before its turn
        }
        try {
            r.listener.onEvent(event);
            delivered++;
        } catch (RuntimeException e) {
            failures.add(new ListenerFailure<>(r.listener, event, e));
        }
    }
    return new Delivery<>(delivered, failures);
}
```

Each line is a decision:

- **Order.** Listeners run in subscription order, on the publishing thread. Refactoring.Guru lists unspecified notification order as a drawback of the pattern in general,[^rg] and the JDK documents the same weakness in its own deprecated `Observable`, whose notification order is unspecified.[^obs] Choosing an order and writing it down costs nothing here, so do it.
- **Snapshot.** `CopyOnWriteArrayList` makes a fresh copy on each change, which its documentation calls ordinarily too costly but possibly more efficient when traversals vastly outnumber mutations, and its iterator uses the array as it was when the iterator was created, so it is guaranteed not to throw `ConcurrentModificationException` and does not reflect later changes.[^cow] Subscriptions change rarely and publishes are frequent, which is exactly its sweet spot. If listeners churned constantly the copying would hurt.
- **Failure isolation.** A `RuntimeException` from one listener is captured in the returned `Delivery` and the loop continues. Nothing is swallowed: the publisher gets back the delivered count and every `ListenerFailure` with the listener, the event and the cause, and decides whether to log, count or rethrow. `Error`s such as `OutOfMemoryError` are deliberately not caught.
- **Thread.** Delivery is synchronous. A slow listener slows the publisher, which is a real cost but a simple and honest one. Moving to an asynchronous queue changes the contract (ordering, back-pressure, shutdown, lost events at a crash) and is a separate design, not a flag.
- **Handle.** `subscribe` returns a `Subscription` whose `cancel()` is idempotent and which implements `AutoCloseable`, so a subscriber that owns a lifetime can release it.

## Failure trace: the list-and-loop bus

`NaiveBus` is what most first versions look like: an `ArrayList<Consumer<E>>` walked with a for-each. Three tests reproduce its failures.

**1. One bad listener starves the rest.** Listeners `a`, `boom`, `c` are subscribed.
1. `publish` calls `a`, which records its event.
2. It calls `boom`, which throws `IllegalStateException`.
3. The exception escapes the loop. `c` is never called and the publisher sees an exception from code it does not own.
4. The test `naiveBusStopsAtFirstFailureAndSkipsTheRest` asserts only `a` ran. The `EventBus` version records `a` and `c` and returns one failure.

**2. Self-unsubscribe during the walk.** A one-shot listener removes itself while the loop is running.
1. The list is `[once, x, y]`; the loop is at index 0.
2. `once` calls `unsubscribe`, so the list shrinks and its modification count changes.
3. The next call to the iterator's `next()` detects the change and throws `ConcurrentModificationException`. The `ConcurrentModificationException` documentation says such fail-fast behaviour is thrown on a best-effort basis and is for detecting bugs.[^cme]
4. In `NaiveBus` the publish fails and `x`, `y` are skipped. In `EventBus` the one-shot is cancelled, `x` and `y` still run, and on the next publish only they run: `[once, b, c, b, c]`.

**3. The listener nobody removes.** `LeakyDashboard` subscribes in its constructor and exposes no way to stop. The bus lives for the whole process, so the dashboard stays reachable and keeps handling events after the screen it served is gone. The test `closingAnOwnerStopsItsDeliveryButALeakyOwnerKeepsReceiving` shows two subscribers, one `close()` on `LowStockAlert`, and the bus count falling to one while the leaky dashboard still receives updates. Weak references are sometimes proposed as the fix, but they make delivery depend on when the garbage collector runs, so they are hard to test and hard to reason about. An explicit lifetime, a handle that is closed, is deterministic.

## Re-entrancy and snapshot rules

A listener may call `publish` again, directly or through the inventory. Unbounded recursion would be a stack overflow, so the bus keeps a per-thread depth counter and throws `IllegalStateException` past `maxDepth`. The test uses a listener that republishes every event with `maxDepth = 3`: the listener runs exactly three times, the deepest call fails, and because the listener rethrows what it sees the outer `Delivery` carries one failure whose root cause says `re-entrant publish deeper than 3`. The rule is written down, tested and cannot exhaust the stack.

Two more rules fall out of the snapshot. A listener added during a publish misses the current event and gets the next one (`listenerAddedDuringPublishMissesThisEventButGetsTheNext`). A listener cancelled by an earlier listener before its turn is skipped (`listenerCancelledBeforeItsTurnIsSkipped`), because each registration has an `active` flag checked at delivery time. Both rules are choices; the alternatives are defensible, and the point is to pick one and test it.

## Concurrency

The bus itself is safe to use from several threads: the list is concurrent and the flags are atomic. The test `concurrentPublishersWithChurningSubscribersLoseNoEventForStableListeners` runs four publishers of 200 events each while another thread subscribes and cancels 200 times; the stable listener counts exactly 800 events and the final subscriber count is one. It uses a fixed pool, a latch to release all threads at once, a bounded `get` with a 5-second timeout and `shutdownNow()` in `finally`, so a hang fails fast instead of blocking the build. The test shows the absence of a lost event in the runs made; it is not a proof. What the bus cannot make safe is the listeners themselves: a listener that mutates shared state must synchronise it, which is why `LowStockAlert` keeps its alert list in a synchronised wrapper.

## Trade-offs

| Choice | Gain | Cost |
|---|---|---|
| Synchronous delivery | Simple, ordered, easy to test | Slow listener slows publisher; deep call stacks |
| Copy-on-write listener list | Safe iteration with no locks | Each subscribe copies; poor if listeners churn |
| Failure captured in `Delivery` | Isolation without hiding errors | Caller must look at the result |
| Event carries all data | No call-backs, no lock inversions | Larger event; snapshot may be stale |
| Explicit `Subscription` | Deterministic cleanup | Owners must remember to close |

## When not to use Observer

- **One known collaborator.** If the inventory only ever informs an alert service, call it through an interface (see [dependency inversion and seams](/java-lld/dependency-inversion-and-seams/)). A bus hides the call path and makes debugging harder.
- **You need a result back.** Observers do not reply. If the publisher needs a veto or a value, use a method call or a chain.
- **Strict ordering or durability across crashes.** An in-memory bus loses events when the process dies. Use a durable log or an outbox, as in [commands, results and domain events](/java-lld/commands-results-and-domain-events/).
- **Cascades of listeners publishing events.** Causality becomes hard to follow; the depth guard turns a runaway into a failure but does not make the design clear.
- **The JDK's `Observable`.** It is deprecated because its event model is limited, its order unspecified and its state changes are not in one-for-one correspondence with notifications.[^obs]

## Exercise

Add a `PriceChanged` event type to the system without editing `EventBus`.

1. Make a second `EventBus<PriceChanged>` and a `PriceInventory` that publishes after releasing its lock.
2. Write a listener that throws on a particular SKU and show in a test that the other listeners still run and the failure is in the `Delivery`.
3. Write a test where a listener cancels a later listener's subscription during delivery and assert that listener is skipped.
4. Add a listener that republishes a derived event and show the depth limit stops a cycle between two buses.

**Acceptance criteria:** `EventBus` is unchanged; no test uses `Thread.sleep`; every concurrent test has a latch, a bounded wait and `shutdownNow`; and the failing listener's cause is asserted by message.

<details class="knowledge-check">
<summary>What contract questions must an Observer implementation answer, and why is a plain list-and-loop bus risky?</summary>

It must say in what order listeners run, on which thread, what happens when one throws, what happens when listeners are added or removed during delivery, how re-entrant publishes are bounded, and how a subscriber lets go. A list-and-loop bus answers none of them: one exception stops delivery to the rest, self-unsubscribe during the loop triggers a `ConcurrentModificationException`, and a subscriber with no handle stays reachable and active forever. The `EventBus` runs listeners in subscription order on the publisher's thread over a snapshot, captures each `RuntimeException` in the returned `Delivery`, skips cancelled listeners, limits nested publishes by depth, and returns an idempotent `Subscription`.

For the exercise: the second bus is a separate instance, the failing listener appears in `failures()` with its cause message, the cancelled listener is skipped via its active flag, and the depth limit stops the two-bus cycle with `re-entrant publish deeper than N`.

</details>

**Takeaway:** an observer list is a contract about order, threads, failure, change during delivery and lifetime; write each answer down, test it, return failures instead of hiding them and give every subscriber a way to let go.

Evidence: [EventBus.java](/examples/java-lld/src/main/java/lld/m05/observerandeventlisteners/EventBus.java), [Inventory.java](/examples/java-lld/src/main/java/lld/m05/observerandeventlisteners/Inventory.java), [LowStockAlert.java](/examples/java-lld/src/main/java/lld/m05/observerandeventlisteners/LowStockAlert.java), [Delivery.java](/examples/java-lld/src/main/java/lld/m05/observerandeventlisteners/Delivery.java), [NaiveBus.java](/examples/java-lld/src/main/java/lld/m05/observerandeventlisteners/demo/NaiveBus.java), [LeakyDashboard.java](/examples/java-lld/src/main/java/lld/m05/observerandeventlisteners/demo/LeakyDashboard.java). Run `mvn -Dtest='lld.m05.observerandeventlisteners.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 62 test executions, 0 failures; the concurrent publisher/subscriber test runs 50 times. Related: previous lesson [construction, factories and builders](/java-lld/construction-factories-and-builders/), next [decorators, chains and pipelines](/java-lld/decorator-chain-and-pipelines/), [state and mediator](/java-lld/state-and-mediator/), [locks and deadlocks](/system/learn/locks-and-deadlocks/).

## References

[^rg]: Refactoring.Guru, [Observer](https://refactoring.guru/design-patterns/observer): intent; the subscription mechanism of a stored list plus add and remove methods; applicability to a dynamic set of observers; the drawback that subscribers are notified in random order; the relation to Mediator. Secondary source; read in full.
[^obs]: Oracle, [Observable (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Observable.html): the deprecation note stating the limited event model, unspecified notification order and lack of one-for-one correspondence between state changes and notifications. Primary source.
[^cow]: Oracle, [CopyOnWriteArrayList (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CopyOnWriteArrayList.html): the class description of copy-on-mutation cost and the snapshot iterator that cannot throw `ConcurrentModificationException`. Primary source.
[^cme]: Oracle, [ConcurrentModificationException (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ConcurrentModificationException.html): fail-fast iterators and the best-effort wording. Primary source.
