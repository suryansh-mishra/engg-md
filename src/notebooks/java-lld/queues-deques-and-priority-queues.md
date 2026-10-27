---
title: "Queues, deques and priority queues"
subtitle: "A queue's contract is about which element leaves next and how failure is reported; a priority queue is a heap in an array that promises only the head, never a full sorted order."
description: "Use ArrayDeque as a stack and a queue, read a working array-based min-heap to see why a PriorityQueue is not sorted when iterated, make equal priorities deterministic with a sequence number, and cancel tasks lazily."
readingTime: "14 min"
---

Work arrives faster than it can be done, so systems keep a waiting line. Which element should be served next is a design decision, and Java gives you three answers: oldest first (a queue), newest first (a stack), or most important first (a priority queue). This lesson explains each contract, opens up the heap behind the priority queue, and builds a task queue with two behaviours that interviews love to ask about: deterministic ties and cancellation.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/queues-deques-and-priority-queues.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/queues-deques-and-priority-queues.svg" width="960" height="540" loading="lazy" alt="Left: a deque with addFirst and addLast on both ends. Middle: a binary min-heap drawn as a tree and as the array 1, 2, 4, 5, 3 with parent index formula (i minus 1) divided by 2 and a sift-up of value 2 from index 3. Right: a task queue where each item carries a priority and a sequence number, and a cancelled task id is removed from a live set and skipped when it reaches the head." /></a>
  <figcaption>Figure 1. A deque works at both ends; a heap keeps the minimum at index 0 only; the task queue breaks ties with a sequence number and cancels lazily.</figcaption>
</figure>

## Queue contract: two ways to fail

The `Queue` interface is "a collection designed for holding elements prior to processing". Each of its operations exists in two forms: "one throws an exception if the operation fails, the other returns a special value (either null or false, depending on the operation)".[^queue-api] Insert is `add` (throws) or `offer` (special value); remove is `remove()` (throws) or `poll()` (returns `null` when empty); inspect is `element()` (throws) or `peek()` (returns `null`).

Choose by what an empty queue means to the caller. If "nothing waiting" is normal, as for a worker loop that polls, use `poll()` and test for `null`. If an empty queue is a bug, use `remove()` and let the exception point at it. The earlier lesson's tests asserted exactly this difference ([collection contracts and unmodifiable views](/java-lld/collection-contracts-and-unmodifiable-views/)).

That `null` is a signal, so queues should not hold `null`: the documentation says "even in the implementations that permit it, null should not be inserted into a Queue, as null is also used as a special return value by the poll method".[^queue-api] `ArrayDeque` and `PriorityQueue` both reject `null` elements outright.[^arraydeque-api][^pq-api]

## `ArrayDeque`: stack and queue in one

A **deque** (pronounced "deck") is a double-ended queue: you can add and remove at both ends. `ArrayDeque` is a "resizable-array implementation of the Deque interface" with no capacity limit, which "is likely to be faster than Stack when used as a stack, and faster than LinkedList when used as a queue", with most operations in amortized constant time. It is "not thread-safe".[^arraydeque-api] The `Deque` documentation tells you to use a deque rather than the legacy `Stack` class for last-in-first-out use.[^deque-api] The test exercises it:

```java
Deque<String> deque = new ArrayDeque<>();
deque.addLast("a"); deque.addLast("b"); deque.addFirst("z");
assertEquals(List.of("z", "a", "b"), List.copyOf(deque));
assertEquals("z", deque.pollFirst());
assertEquals("b", deque.pollLast());
assertThrows(NullPointerException.class, () -> deque.addLast(null));
```

Used as a queue you add at one end and remove at the other; as a stack you add and remove at the same end. Pick one role per variable and name it for that role, so a reader knows whether `pop` or `poll` is the right verb.

## Priority queues and the heap

A **priority queue** hands back the *least* element according to an ordering, whatever order the elements arrived in. `PriorityQueue` is "an unbounded priority queue based on a priority heap", ordered by natural ordering or a `Comparator`, and "the head of this queue is the least element with respect to the specified ordering".[^pq-api] Two sentences in its documentation matter in a design review:

- "If multiple elements are tied for least value, the head is one of those elements -- ties are broken arbitrarily."
- The iterator is "not guaranteed to traverse the elements of the priority queue in any particular order", and "if you need ordered traversal, consider using `Arrays.sort(pq.toArray())`".[^pq-api]

To see why, read the heap. `IntMinHeap` is a **binary min-heap** stored in an `int[]` array. A heap is a tree where every parent is no larger than its children. It is stored in the array without pointers: the children of index `i` are at `2i + 1` and `2i + 2`, and the parent of `i` is at `(i − 1) / 2`. Only the *invariant* "no child is smaller than its parent" is maintained, which puts the minimum at index 0 and nothing else in order.

**Insertion** puts the new value at the end and *sifts up*: while its parent is larger, move the parent down. **Removal of the minimum** takes index 0, moves the last element into the hole at the top, and *sifts down*: swap with the smaller child until the invariant holds. I ran the heap on `5, 1, 4, 2, 3` and printed the array after each step:

```text
add 5 -> [5]
add 1 -> [1, 5]
add 4 -> [1, 5, 4]
add 2 -> [1, 2, 4, 5]
add 3 -> [1, 2, 4, 5, 3]
poll 1 -> [2, 3, 4, 5]
poll 2 -> [3, 5, 4]
poll 3 -> [4, 5]
poll 4 -> [5]
poll 5 -> []
```

Follow `add 2`: it goes to index 3, its parent at index 1 is 5, which is larger, so 5 moves down to index 3 and 2 settles at index 1 (its new parent, 1, is not larger). Look at the array `[1, 2, 4, 5, 3]`. It is *not* sorted: 5 sits before 3. Yet polling returns 1, 2, 3, 4, 5, which the test `priorityQueueRemovesInOrderButIterationOrderIsNotSorted` asserts. Both `add` and `poll` touch one root-to-leaf path, so each costs O(log n), where n is the number of elements; the `PriorityQueue` documentation states "O(log(n)) time for the enqueuing and dequeuing methods", "linear time for the remove(Object) and contains(Object) methods", and constant time for `peek` and `size`.[^pq-api] The heap is cheap because it promises so little.

The test `ourHeapAgreesWithPriorityQueueOnRandomOperationsAndKeepsItsInvariant` runs 5,000 random adds and polls with a fixed seed against the real `PriorityQueue`, checking after each step that the sizes match, that `invariantHolds()` is true and that every polled value is identical. That is evidence for the educational heap's correctness on that seeded sequence, not a proof. For the real class, iterating a `PriorityQueue` built from the same list printed `[1, 2, 4, 5, 3]` on this JDK. This is an observation; the documentation says order is unspecified and you must not depend on it.

## Deterministic ties and lazy cancellation

Real task queues need two things a plain `PriorityQueue` does not give: stable behaviour for equal priorities and a way to cancel. `TaskQueue` adds both.

```java
private record Item(String id, int priority, long sequence) {}
private final PriorityQueue<Item> heap = new PriorityQueue<>(
        Comparator.comparingInt(Item::priority).thenComparingLong(Item::sequence));
private final Set<String> live = new HashSet<>();
```

Because ties are broken "arbitrarily", the comparator adds a **sequence number** assigned at submission, so among equal priorities the earlier submission runs first. The test submits `c` (priority 2), then `a`, `b`, `d` (all priority 1), and asserts the poll order `a, b, d, c`, then `null`. Without the sequence number the three priority-1 tasks could come out in any order, and a test could pass on one run and fail on another.

**Cancellation** is the other problem. The documentation says `remove(Object)` is linear. For a queue with many waiting tasks, deleting from the middle of the heap is expensive. `TaskQueue` instead cancels *lazily*: `cancel(id)` removes the id from the `live` set and leaves the item in the heap; `poll()` discards items whose id is no longer live:

```java
public String poll() {
    Item item;
    while ((item = heap.poll()) != null) {
        if (live.remove(item.id())) {
            return item.id();
        }
    }
    return null;
}
```

The test submits `a`, `b`, `c`, cancels `a` (returns `true`), cancels `a` again (returns `false`) and a never-submitted id (also `false`), checks `waiting()` is 2, and then polls `b`, then `c`. The cancelled item stays in memory until it reaches the head, which is the price of the trick. A long-lived queue with heavy cancellation needs a purge policy; without one, memory grows with the number of cancelled but not yet reached tasks. Duplicate ids are rejected on submit so that "cancel by id" has one meaning.

The class documents that it is not thread-safe, matching `PriorityQueue` ("Multiple threads should not access a PriorityQueue instance concurrently if any of the threads modifies the queue; use the thread-safe PriorityBlockingQueue").[^pq-api] Concurrent queues are the subject of the later concurrency modules; this lesson's code is single-threaded by design.

## Failure traces

1. **Iterating a `PriorityQueue` to display "the queue in order":** the output looks almost sorted and fails on some inputs. Poll into a list or sort a copy.
2. **Equal priorities reorder between runs:** a fairness bug that only appears under load. Add a sequence number.
3. **`remove(Object)` for cancellation:** each cancel scans the queue; at scale this dominates.
4. **A mutable priority:** a task's priority changes after insertion, but the heap does not re-sift. The comparator now disagrees with the stored positions. (Not run; it follows from the heap invariant and the same reasoning as mutable hash keys in [hash tables and mutable keys](/java-lld/hash-tables-and-mutable-keys/).)
5. **`null` returned as a value:** `poll()` returns `null` for "empty", so a queue holding `null` is ambiguous.

## Edge cases

- Integer comparison in the ordering: use `Integer.compare`-based comparators, not subtraction ([ordering, comparators and sorted collections](/java-lld/ordering-comparators-and-sorted-collections/)).
- `PriorityQueue` with natural ordering and non-comparable elements "may result in ClassCastException".[^pq-api]
- The sequence counter is a `long`, which will not overflow in any realistic run; an `int` could.
- Initial capacity and growth: "the details of the growth policy are not specified".[^pq-api]
- A bounded queue is a different contract: when the line must have a maximum length, `offer` returning `false` is the design (see [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/)).

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| `ArrayDeque` as queue | Fast, simple FIFO | No priorities; not thread-safe | Ordinary FIFO work |
| `ArrayDeque` as stack | Fast LIFO; replaces `Stack` | Same | Undo history, depth-first search |
| `PriorityQueue` | O(log n) add and poll; cheap peek | Iteration unordered; ties arbitrary; `remove(Object)` is linear | Next-most-important selection |
| Sequence number in comparator | Deterministic ties and FIFO among equals | One more field | Always, for task queues |
| Lazy cancellation | O(1) cancel | Cancelled items occupy memory until reached | Frequent cancels, short lifetimes |
| Eager `remove(Object)` | Memory reclaimed at once | Linear scan per cancel | Rare cancels, small queues |

## Exercise: a delayed retry queue

Design `RetryQueue` where each item has an id and a due time in milliseconds. `pollDue(long nowMillis)` returns the next item whose due time is at most `nowMillis`, soonest first, and `cancel(id)` stops a retry.

Acceptance criteria: injected `nowMillis` (no wall-clock calls inside the class); equal due times resolved by submission order; lazy cancellation with a documented trade-off; tests for an empty queue, nothing due yet, two items with equal due time, a cancelled head item and a duplicate id; and a sentence on why the class takes the time as an argument.

<details class="knowledge-check">
<summary>Check your answers</summary>

Order items with `Comparator.comparingLong(Item::dueMillis).thenComparingLong(Item::sequence)`, and keep a `live` set for cancellation as in `TaskQueue`. `pollDue(now)` should `peek` first: if the head is not yet due, return `null` *without removing it*; if the head is cancelled, remove and discard it and look at the next one. A common bug is to `poll` the head and then discover it is not due, losing it.

Tests: empty queue returns `null`; submit due 100, `pollDue(99)` is `null` and `pollDue(100)` returns it; two items due at 100 come out in submission order; cancel the earliest and the next-earliest comes out; submitting a duplicate id throws `IllegalArgumentException`.

Taking the time as an argument makes the class deterministic to test and keeps clock access at the edge, which is the point of a clock abstraction; reading the clock inside would make tests flaky and tie them to the wall clock (see [clocks and causality](/system/learn/clocks-and-causality/)).

Lazy cancellation trade-off: O(1) cancel in exchange for cancelled items occupying memory until they reach the head, so mention a purge threshold.

</details>

**Takeaway:** A queue contract is which element leaves next and how emptiness is reported. A `PriorityQueue` is a heap that guarantees only the head, so add a sequence number for deterministic ties, never rely on iteration order, and cancel lazily when scans would be too slow.

Evidence: [IntMinHeap.java](/examples/java-lld/src/main/java/lld/m03/queuesdequesandpriorityqueues/IntMinHeap.java), [TaskQueue.java](/examples/java-lld/src/main/java/lld/m03/queuesdequesandpriorityqueues/TaskQueue.java), [the test](/examples/java-lld/src/test/java/lld/m03/queuesdequesandpriorityqueues/QueuesDequesAndPriorityQueuesTest.java). Run `mvn -Dtest='lld.m03.queuesdequesandpriorityqueues.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The step-by-step heap trace and the `PriorityQueue` iteration output came from a separate scratch program run with `javac --release 21`, not from the test. The exercise, the mutable-priority trace and the memory-growth remark were not run. Related: [ordering, comparators and sorted collections](/java-lld/ordering-comparators-and-sorted-collections/), next [access order, iteration and fail-fast iterators](/java-lld/access-order-iteration-and-fail-fast-iterators/).

## References

[^queue-api]: Oracle, [Java SE 21 API, `java.util.Queue`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Queue.html), as retrieved: the two forms of each operation (throws versus special value), the summary table, and the advice not to insert `null`.
[^deque-api]: Oracle, [Java SE 21 API, `java.util.Deque`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Deque.html), as retrieved: deques as LIFO stacks, preferred to the legacy `Stack` class.
[^arraydeque-api]: Oracle, [Java SE 21 API, `java.util.ArrayDeque`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ArrayDeque.html), as retrieved: resizable array, no capacity restriction, not thread-safe, null elements prohibited, likely faster than `Stack` and `LinkedList`, amortized constant time.
[^pq-api]: Oracle, [Java SE 21 API, `java.util.PriorityQueue`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/PriorityQueue.html), as retrieved: head is the least element, ties broken arbitrarily, iterator order unspecified, complexity of operations, not synchronized, and `PriorityBlockingQueue` for threads.
