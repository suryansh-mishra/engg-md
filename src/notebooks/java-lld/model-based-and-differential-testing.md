---
title: "Model-based and differential testing"
subtitle: "When you cannot list the right answers, compare against something simple that is obviously right. Drive a fast implementation and a slow model with the same random commands and stop at the first step where they disagree."
description: "Test a linked-list LRU cache against a deliberately naive list model with 10,000 seeded sequences of 40 commands. See how a stale-recency mutant hides from write-only scripts, how the first divergence and its seed replay a failure, and where an oracle runs out: shared misconceptions, unreached states, and anything concurrent."
readingTime: "18 min"
---

Some code has no short list of right answers. A cache's behavior depends on the entire history of calls, so the tester must write out the expected result for every history, or must have something that computes it. Model-based testing supplies that something: a small, slow, obviously correct implementation of the same contract, run alongside the real one on the same random commands. The two must agree after every step. This lesson applies the idea to a least-recently-used cache and is honest about what the agreement does and does not establish.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/model-based-and-differential-testing.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/model-based-and-differential-testing.svg" width="960" height="540" loading="lazy" alt="Two parallel lanes driven by one command script. The top lane is the linked-list cache and the bottom lane is the list model. After every command a comparison box checks the returned value and the size. A hand-traced example with capacity 2 shows a get refreshing key 1 in the real cache and model but not in the mutant, so the next put evicts key 2 in the first two and key 1 in the mutant, and the comparison reports a divergence at command index 3." /></a>
  <figcaption>Figure 1. One script, two implementations, a comparison after every step. The first mismatch names the command that exposed it.</figcaption>
</figure>

## The cast

| Piece | Role | Class |
| --- | --- | --- |
| Implementation under test | Fast structure, easy to get subtly wrong | `LruCache` (hash map plus doubly linked list with sentinels) |
| Model, or oracle | Slow, obviously correct semantics | `NaiveLruModel` (an `ArrayList`, least recent at index 0, linear scans) |
| Mutant | A plausible bug used to prove the test can fail | `StaleRecencyLruCache` (`get` never refreshes recency) |
| Script | A seeded random sequence of commands | `Sequence(capacity, commands)` |

The two real classes share the contract spelled out in the `LruCache` Javadoc: size never exceeds capacity; `get` on a hit and `put` both count as a use; inserting a new key into a full cache evicts the least recently used key; `put` returns the evicted key. The model has no structure to get wrong: it moves an entry to the end of the list on use and removes index 0 on eviction. If you can read `NaiveLruModel` in a minute and agree with it, you can trust it more than the pointer manipulation in `LruCache`. The cost of that trust is that you must actually read it.

The same idea goes by another name when the two sides are two real implementations of one specification, say an old and a rewritten pricing engine; that is differential testing. Here one side is simply designed to be dull.

## Generating a script

Everything flows from one seed, so a failing sequence is a single `long`:

```java
static Sequence generate(long seed) {
    SplittableRandom random = new SplittableRandom(seed);
    int capacity = 1 + random.nextInt(5);
    List<Command> commands = new ArrayList<>();
    for (int i = 0; i < COMMANDS_PER_SEQUENCE; i++) {
        int roll = random.nextInt(10);
        Kind kind = roll < 4 ? Kind.GET : roll < 8 ? Kind.PUT : Kind.REMOVE;
        commands.add(new Command(kind, random.nextInt(8), random.nextInt(1000)));
    }
    return new Sequence(capacity, commands);
}
```

Capacity is 1 to 5, keys are drawn from only eight values, and the mix is 40 percent `get`, 40 percent `put`, 20 percent `remove`. The small key space is deliberate: with eight keys and capacity of at most five, evictions, hits, misses and re-insertions happen constantly. With a million possible keys, almost every `get` would miss and the recency logic would barely run. `SplittableRandom` produces "identical sequences of values" for the same seed in the same program, which is what makes `generate(seed)` replayable.[^splittable] The seed for sequence `i` is `SEED + i` with `SEED = 7_654_321`.

## Comparing step by step

A small `Subject` interface (`get`, `put`, `remove`, `size`) lets one driver run the real cache, the mutant and the model. The comparison returns the index of the first disagreement:

```java
static int firstDivergence(Sequence sequence, Function<Integer, Subject> subjectFactory) {
    Subject subject = subjectFactory.apply(sequence.capacity());
    Subject model = model(sequence.capacity());
    for (int i = 0; i < sequence.commands().size(); i++) {
        Command c = sequence.commands().get(i);
        Object actual;
        Object expected;
        switch (c.kind()) {
            case GET -> { actual = subject.get(c.key()); expected = model.get(c.key()); }
            case PUT -> { actual = subject.put(c.key(), c.value()); expected = model.put(c.key(), c.value()); }
            default -> { actual = subject.remove(c.key()); expected = model.remove(c.key()); }
        }
        if (!actual.equals(expected) || subject.size() != model.size()) {
            return i;
        }
    }
    return -1;
}
```

Checking after every command, not only at the end, matters. A wrong eviction at command 12 might be repaired by later activity, leaving identical final contents, but the returned eviction key at command 12 already differed. Stopping at the first mismatch also gives the shortest prefix, which is what you replay. The comparison covers return values and `size()`, because those are what callers can observe; it does not peek inside the list.

`realCacheAgreesWithTheModelOnTenThousandSeededSequences` runs 10,000 sequences of 40 commands and asserts the loop executed 400,000 commands, so a bug that quietly shortened the loop could not pass. Its message includes the seed and the diverging index. It passes on OpenJDK 21.0.13.0.2.

## Proving the test can fail

An oracle test that has never failed has not been shown capable of it. `StaleRecencyLruCache` is a plausible bug: it keeps entries in insertion order and its `get` returns the value without updating that order. It behaves as an LRU on write-only scripts, so a short hand-written test can easily miss it. `aHandWrittenScriptShowsWhyTheMutantLooksPlausibleUntilARecencyReadMatters` shows both sides with capacity 2:

1. `put(1)`, `put(2)`, `put(3)` with no reads: all three implementations evict key 1, and `firstDivergence` returns `-1`.
2. `put(1)`, `put(2)`, `get(1)`, `put(3)`: the real cache and the model treat `get(1)` as a use, so key 2 is least recent and `put(3)` evicts 2. The mutant's order is still 1 then 2, so it evicts 1. `put` returns an evicted key, and `Optional[2]` is not equal to `Optional[1]`, so the divergence is at index 3. The same script run against the real cache returns `-1`.

On random scripts, the mutant is caught in many sequences. The test comment records "4462 of 10,000" and asserts only that detection exceeds 10 percent, a deliberately loose bound that says detection is not rare. I reran the same loop in a separate program on JDK 21 and counted 4,462 as well. The first detecting seed is `7654321` itself: its script of capacity 5 diverges at command index 12. Tracing it by hand: after the inserts and a `get(7)` at index 10, the real cache's least recent key is 3 while the mutant's oldest insertion is 7, so the `put(5)` at index 12 evicts 3 in the real cache and 7 in the mutant. `theStaleRecencyMutantIsCaughtAndTheFailingSeedReplaysDeterministically` asserts that replaying `generate(firstSeed)` gives the same divergence index.

## Failure trace, end to end

1. Suppose the real cache misbehaved like the mutant: the suite fails with `seed 7654321 diverged at command 12 of Sequence[capacity=5, ...]`.
2. You call `generate(7654321)`, which rebuilds the exact script with no other state.
3. You run the first 13 commands under a debugger and watch both implementations; at index 12 `put` returns different evicted keys.
4. The model's reasoning is on screen in one line, so you decide whether the implementation or the model is wrong. That decision is the human step, and a mistaken model produces a "failure" in a correct implementation.

## Where the oracle runs out

- **Shared misunderstanding.** If both sides encode the same wrong idea, they agree. Suppose the spec says a `put` of an existing key should not count as a use, and both authors forgot. Agreement then proves nothing about the spec. The test is as good as the model and its contract.
- **Unreached states.** Capacity 1 to 5, eight keys and 40 commands cover small spaces thoroughly and large ones not at all. A defect that appears only at capacity 6 or after 200 operations is outside the generated region.
- **Observable behavior only.** The comparison sees returns and size. A corrupted internal list that never shows up in those results passes; an invariant check on the structure is a separate test.
- **No shrinking.** Unlike the previous lesson's runner, `DifferentialLruTest` does not minimize a failing script; it reports the seed and index. Shrinking by deleting commands and re-running `firstDivergence` is a natural extension, and the hand-written four-command script is what a minimal failure looks like.
- **Single thread.** The cache is "NOT thread-safe," as its Javadoc says. A sequential oracle says nothing about interleavings. The JDK's own `LinkedHashMap`, the usual production building block for an LRU, says that in access-ordered mode "merely querying the map with get is a structural modification," so even concurrent readers need external synchronization.[^lhm] Concurrent behavior needs the techniques in [testing concurrent code honestly](/java-lld/testing-concurrent-code-honestly/).
- **Model cost.** The model uses linear scans. That is fine at capacity 5; it would be slow at scale, which is why the model is for tests only.

## Trade-offs

| Choice | Benefit | Cost |
| --- | --- | --- |
| Naive model | Easy to review; finds subtle logic bugs | Only as right as the author's reading of the spec |
| Many short random scripts | Broad coverage of command mixes | Rare deep states stay unvisited |
| Compare after every step | Earliest, cheapest-to-debug failure | Slower than comparing the end state |
| Small key space | High collision and eviction rate | May under-test sparse-key behavior |
| Mutant test | Shows the test can fail | One mutant is a sample, not coverage |

## Exercise

Extend `DifferentialLruTest` with a shrinker. Acceptance criteria: take a failing `Sequence` for the mutant, repeatedly try removing one command at a time and keep any shorter sequence that still diverges, stopping when no single removal does; assert that the result is shorter than the original 40 commands and that `firstDivergence` still reports a divergence for it; print the shrunk script and compare its length with the four-command hand script; explain in two sentences why the result must contain a `GET` and why the minimal capacity is 2; and add a second mutant that fails to evict on a full cache and show the same driver detects it, without changing `firstDivergence`.

<details class="knowledge-check">
<summary>The real cache matched the model on 10,000 sequences. What can you conclude, and what can't you?</summary>

You can conclude that within the generated space, capacities 1 to 5, eight keys, 40 commands and this command mix, no sequence made the observable results or size differ from the model's, and that the model is simple enough for you to have checked it by reading. You cannot conclude the cache is correct for larger capacities, for other key distributions, under concurrent use, or against a specification the model misreads. Also, an oracle test is only as credible as its ability to fail, which is why the mutant matters: it detected the stale-recency defect in 4,462 of 10,000 sequences.

</details>

**Takeaway:** when no list of expected answers exists, drive the fast implementation and a dull model with the same seeded commands, compare after every step, prove the test fails on a mutant, and keep in mind that agreement is evidence within the generated space, not proof.

Evidence: [LruCache.java](/examples/java-lld/src/main/java/lld/m10/modelbasedanddifferentialtesting/LruCache.java), [NaiveLruModel.java](/examples/java-lld/src/main/java/lld/m10/modelbasedanddifferentialtesting/NaiveLruModel.java) and [StaleRecencyLruCache.java](/examples/java-lld/src/main/java/lld/m10/modelbasedanddifferentialtesting/demo/StaleRecencyLruCache.java). Run `mvn -Dtest='lld.m10.modelbasedanddifferentialtesting.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 4 tests in `DifferentialLruTest`, 0 failures. The 4,462 detection count and the first divergence at command 12 come from a separate run of the same loop on JDK 21. Limitations: sequential only, small generated space, no shrinking. Related: [the in-memory cache case](/java-lld/case-in-memory-cache/), [property-based tests](/java-lld/property-based-tests-for-invariants/), [table-driven and state-machine tests](/java-lld/table-driven-and-state-machine-tests/) and [TTL and eviction](/system/learn/ttl-and-eviction/).

## References

[^splittable]: JDK 21 API, [`SplittableRandom`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/SplittableRandom.html): instances created with the same seed in the same program generate identical sequences of values.
[^lhm]: JDK 21 API, [`LinkedHashMap`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/LinkedHashMap.html): access-ordered maps are suited to LRU caches; the class is not synchronized, and in access-ordered mode a `get` is a structural modification.
