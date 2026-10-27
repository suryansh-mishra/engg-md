---
title: "The Java memory model in practice"
subtitle: "Program order, synchronization order and happens-before are three different relations. A data race is defined by the last one, and a race-free program behaves as if one thread ran at a time between synchronization points, not as if its operations were atomic."
description: "Use the Java Language Specification's happens-before rules as a working tool: classify six snippets as ordered or racing, run them through an executable trace model, and separate data races, race conditions and the weak guarantees Java still gives racy code."
readingTime: "16 min"
---

The previous lessons each established one edge: unlock before the next lock, volatile write before a read, thread start and join. This lesson combines them into the tool you use to read any concurrent Java fragment: the **happens-before** relation of the Java Memory Model (JMM). It states what the Java Language Specification (JLS) says, claim by claim, and gives you a small executable model, `HappensBefore`, that applies the rules to a recorded trace so you can check six worksheet snippets instead of trusting intuition.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/the-java-memory-model-in-practice.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/the-java-memory-model-in-practice.svg" width="960" height="540" loading="lazy" alt="Left: two thread lanes with six actions and arrows for program order, a volatile write to read edge, and an unlock to lock edge, plus a dashed pair marked data race with no edge between them. Right: three nested sets labelled data race free, correctly synchronized and sequentially consistent, a separate box for race conditions that can occur inside race-free programs, and a note that Java racy programs are weak but not undefined." /></a>
  <figcaption>Figure 1. Left: edges in one trace; the dashed pair has none and is a data race. Right: a race-free program appears sequentially consistent, yet can still be logically wrong.</figcaption>
</figure>

## Three relations, kept apart

The specification builds the model from separate relations, and most confusion comes from merging them.

- **Program order.** For each thread, program order "is a total order that reflects the order in which these actions would be performed according to the intra-thread semantics of t."[^jls-po] It orders one thread's own actions and says nothing about any other thread.
- **Synchronization order.** "A synchronization order is a total order over all of the synchronization actions of an execution." Synchronization actions include volatile reads and writes, monitor locks and unlocks, and the actions that start a thread or detect that it has terminated.[^jls-sync]
- **Happens-before.** The relation that matters for correctness. If x and y are in the same thread and x comes first in program order, then hb(x, y). If x synchronizes-with a following y, then hb(x, y). And it is transitive: hb(x, y) and hb(y, z) give hb(x, z).[^jls-hb]

Two warnings. First, hb is a partial order: most pairs of actions from different threads are unordered, which is the normal case. Second, an edge does not mean the actions happen in that order on the hardware: "the presence of a happens-before relationship between two actions does not necessarily imply that they have to take place in that order in an implementation," provided no code sharing an edge can observe the difference.[^jls-hb] An edge is a visibility guarantee, not a clock.

## The definition that decides everything

Two accesses to the same variable are **conflicting** "if at least one of the accesses is a write."[^jls-shared] And: "When a program contains two conflicting accesses that are not ordered by a happens-before relationship, it is said to contain a data race."[^jls-hb] So a **data race** is a statement about the relation: two conflicting accesses, same variable, no hb path in either direction. It is a property of one execution of a program, and a program contains a data race if some execution does.

A **race condition**, by contrast, is a logic defect: the result depends on how correctly ordered operations interleave. The JLS separates them: "Sequential consistency and/or freedom from data races still allows errors arising from groups of operations that need to be perceived atomically and are not."[^jls-po] A lost update on a volatile counter is a race condition with no data race; a plain read of a flag written without any edge is a data race whether or not a run goes wrong.

The reward is the model's central guarantee: "A program is correctly synchronized if and only if all sequentially consistent executions are free of data races. If a program is correctly synchronized, then all executions of the program will appear to be sequentially consistent."[^jls-hb] You may reason as if actions ran one at a time in a total order, with no reordering to consider; that does not make compound operations atomic.

## Java is not C, but racy code is still weak

A data race in Java is not "undefined behavior" as in C and C++. Operations that are not inter-thread actions, "such as reads of array lengths, executions of checked casts, and invocations of virtual methods, are not directly affected by data races. Therefore, a data race cannot cause incorrect behavior such as returning the wrong length for an array."[^jls-hb]

What you lose is the strong guarantee. For a racy program the rule is **happens-before consistency**: a read r "is allowed to observe a write w" if r is not ordered before w and there is no intervening write w' with hb(w, w') and hb(w', r). "Informally, a read r is allowed to see the result of a write w if there is no happens-before ordering to prevent that read."[^jls-hbc] The JLS's Table 17.4.5-A is captioned "Behavior allowed by happens-before consistency, but not sequential consistency." My reading of the definition, not a quoted rule: a reader of two variables can see the later write to one and the earlier value of the other. Causality requirements (§17.4.8) are outside this lesson's model.

So racy Java is *defined but weak*: you cannot say which value a racy read returns, and a test that passes on one machine proves nothing. That is why this repository argues race-freedom from edges instead of hunting races by running code.

## Long and double

One rule is easy to forget because it rarely fires. For non-volatile `long` and `double`, "a single write ... is treated as two separate writes: one to each 32-bit half," so a racy reader may see half of one write and half of another. "Writes and reads of volatile long and double values are always atomic," and references are always atomic.[^jls-long] Implementations are "encouraged to avoid splitting 64-bit values where possible," and programmers are advised to declare shared 64-bit values `volatile` or synchronize.[^jls-long] The test `volatileLongIsNeverTornBetweenTwoBitPatterns` writes alternating `0L` and `-1L` to a volatile `long` 300,000 times while the main thread reads 300,000 times and counts values that are neither: zero. A plain `long` would not show tearing on a 64-bit HotSpot JVM either, so the weak case is not reproduced here.

## An executable model

`HappensBefore` takes a recorded trace, a list of `Action(thread, kind, target)`, and builds the edges above. Program order links every action to each later action of the same thread. Synchronizes-with adds the JLS edges:

```java
if (a.kind() == Kind.UNLOCK && b.kind() == Kind.LOCK && sameTarget) {
    edges.add(new Edge(i, j, "unlock " + a.target() + " synchronizes-with later lock"));
} else if (a.kind() == Kind.VOLATILE_WRITE && b.kind() == Kind.VOLATILE_READ && sameTarget) {
    edges.add(new Edge(i, j, "volatile write " + a.target() + " synchronizes-with later read"));
}
```

List position plays the role of the synchronization order. Start links to the first action of the started thread, and a thread's last action links to a `join` on it.[^jls-sync] The constructor closes the relation transitively and `dataRaces()` reports conflicting normal accesses ordered in neither direction:

```java
boolean bothSynchronization = a.isVolatile() && b.isVolatile();
if (conflicting && !bothSynchronization && !ordered[i][j] && !ordered[j][i]) {
    races.add(new Race(i, j));
}
```

Two volatile accesses are not reported, because they are totally ordered synchronization actions. The class states its limits: no causality rules, no final-field freeze, no wait or notify, no interrupt edges, and it never says which *value* a read returns. It checks one trace, so "no race found" means "no race in this trace."

## The worksheet

Each row is a trace, the answer, and the rule. The test method names carry the same numbers.

| # | Trace (T1, T2 are threads) | Answer | Rule |
| --- | --- | --- | --- |
| 1 | T1 writes x; T2 reads x | data race | no edge: conflicting accesses, not ordered |
| 2 | T1 writes data, writes volatile ready; T2 reads ready, reads data | no race; data write happens-before data read | program order, volatile write to read, program order, transitivity |
| 3 | T2 reads ready first; T1 writes data and ready; T2 reads data | race on data | the read of the flag came first, so the write-to-read edge does not exist |
| 4 | T1 locks m, writes x, unlocks; T2 locks m, reads x | no race with one monitor; race with m1 and m2 | unlock to lock only on the same monitor |
| 5 | main writes x, starts t; t reads x, writes y; main joins t, reads y | no race | start edge, then join edge |
| 6 | two threads each volatile-read c, then each volatile-write c | no data race, still a lost update | volatile accesses are ordered; compound action is not atomic |

Row 3 is instructive: the flag is volatile, yet the reader's volatile read precedes the writer's volatile write in the synchronization order, so no edge forms and the plain accesses of `data` are unordered. A volatile flag helps only if the reader *saw* the write. Row 4 shows why one monitor matters: with `m1` and `m2` the `Race(1, 4)` on `x` is reported. Row 5 has a negative companion, `joinWithoutTheStartEdgeLeavesTheChildWriteRacing`: drop the `start` action and the child's read is unordered against the parent's write. Another test starts and joins a real thread with a bounded `join(5_000)` and sees the child's write; that shows the edge working, not a proof.

## Failure trace

Row 6 is the JLS sentence made executable. T1 reads c, T2 reads c, T1 writes c, T2 writes c: every access is a synchronization action, the model reports no data race, and the execution appears sequentially consistent. Yet both threads read 0 and both write 1, so an increment is lost. Correct synchronization removed the memory-model problem and left the logic problem; the fix is a lock around the read-write pair or an atomic update.

## Edge cases

- **`Thread.sleep` and `yield` create no edge.** The JLS says "neither Thread.sleep nor Thread.yield have any synchronization semantics."[^jls-sleep] A sleep before a read is not a happens-before relation, however reliable it feels in a test.
- **Default values.** "The default initialization of any object happens-before any other actions (other than default-writes) of a program."[^jls-hb]
- **One trace only.** A data race is defined over executions, so finding none in one trace says nothing about the next.
- **Bounded evidence.** Tests that count torn values are consistent with the guarantee; they are not proofs.

| Way of reasoning | Strength | Weakness |
| --- | --- | --- |
| Enumerate interleavings | Finds lost updates | Misses reordering and visibility; explodes quickly |
| Happens-before edges | Matches the specification; local | Needs every shared access annotated |
| Lock every shared access | Simple, sound | Holds locks wide; deadlock risk (see the [deadlock lesson](/java-lld/deadlock-livelock-starvation-and-contention/)) |
| Immutable or confined data | No edges needed after safe publication | Needs a publication edge (see the [previous lesson](/java-lld/volatile-final-fields-and-safe-publication/)) |

## Exercise

Add a seventh trace: main starts thread `b`, then writes `config`, then starts thread `a`; `a` writes `result` and volatile-writes `done`; `b` volatile-reads `done`, then reads `result` and `config`. Acceptance criteria: build it with `Action` factories; name the pairs the model reports and the edges ordering the rest, with the JLS rule for each; explain in one sentence why a passing run changes nothing.

<details class="knowledge-check">
<summary>Which accesses race in the seventh trace, and why does a passing run not matter?</summary>

`a` writes `result`, then volatile-writes `done` (program order); `b`'s volatile read of `done` comes later in the synchronization order, so the write synchronizes-with it; then `b` reads `result` (program order). Transitivity gives hb(write result, read result), so `result` does not race, provided `b`'s read comes later in the trace. `b`'s read of `config` races with main's write: `b` was started before the write, the start edge orders only what main did before `start`, and nothing else links main to `b`. Two conflicting accesses with no path of edges are a data race. A passing run shows only that one execution produced a value your assertions accepted; a racy read may see any write hb does not forbid. Fix it by starting `b` after the write, or publishing `config` through a volatile or monitor edge that `b` reads.

</details>

**Takeaway:** for every shared variable, find the happens-before path from each write to each read that depends on it; if you cannot name the rule that creates it, you have a data race, and if every path exists you must still ask whether the compound operation is atomic.

Evidence: [HappensBefore.java](/examples/java-lld/src/main/java/lld/m08/thejavamemorymodelinpractice/HappensBefore.java) and [MemoryModelWorksheetTest.java](/examples/java-lld/src/test/java/lld/m08/thejavamemorymodelinpractice/MemoryModelWorksheetTest.java). Run `mvn -Dtest='lld.m08.thejavamemorymodelinpractice.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 9 tests, 0 failures. Limitations: `HappensBefore` is a teaching model of rules 17.4.4 and 17.4.5 for one trace, not the full JMM; non-volatile `long` tearing is not reproduced. See also [data races and happens-before](/os/data-races-and-happens-before/) and [atomics, memory order and safe publication](/os/atomics-memory-order-and-safe-publication/) for the operating-system view.

## References

[^jls-po]: Java Language Specification, Java SE 21, [§17.4.3 Programs and Program Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.3): program order is a total order per thread reflecting intra-thread semantics; sequential consistency definition; "Sequential consistency and/or freedom from data races still allows errors arising from groups of operations that need to be perceived atomically and are not."
[^jls-sync]: Java Language Specification, Java SE 21, [§17.4.2 Actions](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.2) for the list of synchronization actions and [§17.4.4 Synchronization Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.4): the synchronization order is a total order over synchronization actions; unlock synchronizes-with later locks of the same monitor; volatile write with later reads of that variable; start with the first action of the started thread; the final action of a thread with any action that detects its termination, such as `join()`.
[^jls-hb]: Java Language Specification, Java SE 21, [§17.4.5 Happens-before Order](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): program order and synchronizes-with edges; transitivity; hb does not imply implementation order; the data race definition; the array-length sentence; "correctly synchronized" and the sequential-consistency guarantee; default initialization.
[^jls-hbc]: Java Language Specification, Java SE 21, [§17.4.5, happens-before consistency](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.5): "allowed to observe" definition and Table 17.4.5-A, behavior allowed by happens-before consistency but not sequential consistency.
[^jls-shared]: Java Language Specification, Java SE 21, [§17.4.1 Shared Variables](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.4.1): fields and array elements are shared; two accesses are conflicting if at least one is a write.
[^jls-long]: Java Language Specification, Java SE 21, [§17.7 Non-Atomic Treatment of double and long](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.7): non-volatile 64-bit writes may be split; volatile long and double accesses are atomic; references are always atomic; implementation-specific; declare shared 64-bit values volatile or synchronize.
[^jls-sleep]: Java Language Specification, Java SE 21, [§17.3 Sleep and Yield](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html#jls-17.3): neither `Thread.sleep` nor `Thread.yield` has any synchronization semantics.
