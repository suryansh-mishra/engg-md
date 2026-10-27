---
title: "What a Java LLD interview tests"
subtitle: "Low-level design is the part of a design question that a compiler and a test suite can check: types, rules, method contracts and what happens when two callers collide."
description: "Draw the line between low-level and high-level design, learn which artifacts a 45-minute session can realistically produce, see what is scored, and classify ten prompt sentences with a reason for each."
readingTime: "10 min"
---

A **low-level design (LLD)** interview asks you to turn a vague product sentence into a small, correct, testable program. You are judged on the model you choose, the rules you can defend and the code you write, not on how many servers you can draw. This lesson fixes the boundary with high-level design, lists what 45 minutes can actually produce, and shows the one habit that separates a finished answer from a half-built one.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/lld-scope-and-the-interview-loop.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/lld-scope-and-the-interview-loop.svg" width="960" height="540" loading="lazy" alt="Left: a vertical altitude scale with high-level design questions about services, stores and replication at the top and low-level design questions about types, invariants, method contracts and locks at the bottom, with a shaded overlap band for questions that need both. Right: a 45-minute strip split into scope, model, API and states, core code, concurrency and tests, and extensions, each with the artifact it produces." /></a>
  <figcaption>Figure 1. LLD questions are answered inside one process by types, tests and locks. Questions that need a network or a durable store belong to HLD, and some need both.</figcaption>
</figure>

## Where the boundary falls

This course uses a working test rather than a slogan. A question is **LLD** if its answer can be shown to be true by compiling and running code inside one process: a class refuses an invalid state, a method returns a distinguishable failure, a lock makes a check and an update one step. A question is **HLD** if its answer depends on more than one process, a network, or durable storage: how many replicas, which store, what a client does when a call times out. Many real questions need both halves, and good candidates say which half they are answering.

| Question you are asked | Side | Why |
| --- | --- | --- |
| "Only one customer may hold a seat at a time." | LLD | An invariant that one class can enforce and one test can break |
| "Spread the bookings table over several nodes." | HLD | Needs a cluster and a data store |
| "Two app servers get the same checkout; create one order." | Both | The method's result type is LLD; the idempotency key and a unique constraint are HLD |
| "How many worker threads, and what if the queue is full?" | Both | The bounded-queue policy is LLD; sizing against a downstream limit is HLD |

The high-level side already has its own lessons here. [Requirements and invariants](/system/learn/requirements-and-invariants/) is where a system-design answer states what must always be true, and [Design a ticket booking system](/system/learn/design-a-ticket-booking-system/) takes the same domain to the level of stores and services. LLD takes that statement of invariants and asks which class owns each one. Later modules mark every point where an in-process guarantee stops, such as [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), so that you can say "this holds inside one JVM, and with several instances it needs a database constraint" without drifting into a full system design.

## What 45 minutes can produce

A session is short, so the useful skill is choosing artifacts a person can finish. The course uses the same list throughout and teaches the order in [the eight-stage design walkthrough](/java-lld/the-design-walkthrough-protocol/). The minute marks are this course's own budget, drilled later in [timed mock protocol and time budgets](/java-lld/timed-mock-protocol-and-time-budgets/); an interviewer may run a different clock.

| Artifact | What it contains | Roughly when |
| --- | --- | --- |
| Scope sheet | Up to six requirements, at least three non-goals, stated assumptions | Minutes 0 to 5 |
| Model | Entities and values, who owns each rule | Minutes 5 to 12 |
| API and states | At most eight public methods, preconditions, a state diagram if there is a lifecycle | Minutes 12 to 17 |
| Core code | The one distinctive algorithm or policy, compiling | Minutes 17 to 35 |
| Concurrency, failure, tests | The guard, what failure leaves behind, one test per invariant | Minutes 35 to 41 |
| Extensions | Two follow-ups and what each would break, plus the production boundary | Minutes 41 to 45 |

Two points in the table are deliberate. Code is a minority of the time: eighteen of forty-five minutes. A candidate who starts typing at minute three has skipped the artifacts that decide what to type. And the final row is short because it is a spoken statement, not a second design.

## What is scored

The course scores a session on seven dimensions, each from zero to four: requirements and scope, the domain model and its invariants, API and contracts, code correctness and Java fluency, concurrency and failure, testing, and trade-off communication. Three of them, the model, the code and concurrency and failure, are *critical*: a strong mean cannot rescue a weak one. The full anchors, the faults that cap a score, and the pass rule arrive in [the scoring rubric](/java-lld/rubric-and-scoring/). It is worth reading once now because it explains why this course teaches Java semantics, collections and testing before any design pattern: dimension four is a language skill, and dimension five cannot be earned without understanding visibility and atomicity.

## A failure trace: coding before scoping

Take the prompt "design a parking lot".

1. Minute 2. The candidate declares `class ParkingLot { List<Spot> spots; }` and starts adding `park()`.
2. Minute 9. Spots now need sizes, so `Spot` gets an `int size` and a `Vehicle` subclass hierarchy appears.
3. Minute 16. The interviewer asks what happens when two cars arrive at the same instant. Nothing in the code says which spot belongs to which car, and `park()` reads a list and then writes to it.
4. Minute 24. Pricing is requested. There is no `Ticket` and no clock, so the fee is computed from `System.currentTimeMillis()` inside `exit()`.
5. Minute 35. The code does not compile in two places, no test exists, and nobody ever said whether payment, reservations or multiple lots were in scope.

Nothing in that trace is a Java mistake. Every line was reasonable on its own. The failure is that no one fixed the question before answering it. A scope sheet at minute 5 would have excluded payments and reservations, turned "two cars at once" into a stated invariant ("at most one active ticket per spot"), and put the clock on the list of things to inject. That is why the scope sheet is the first artifact and the only one with a hard shape: up to six requirements and at least three non-goals.

## Why Java 21 and why only final features

Every example in this course compiles with `--release 21` and runs on a Java 21 runtime. Java 21 is a long-term-support release; Oracle's roadmap lists 8, 11, 17, 21 and 25 as LTS releases.[^roadmap] JDK 21 reached general availability on 19 September 2023, and its feature list includes record patterns (JEP 440), pattern matching for `switch` (JEP 441), sequenced collections (JEP 431) and virtual threads (JEP 444).[^jdk21] Records and sealed classes arrived earlier, in 16 and 17.[^jeps] The course uses those finished features and no preview feature, so a learner's compiler output matches the text. The next lesson, [the Java 21 baseline and project layout](/java-lld/java-21-baseline-and-project-layout/), shows how the build enforces this and how to record the runtime that produced a result.

Choosing one language level also removes a whole category of interview risk. If you only know Java 8 collections, a sealed hierarchy with an exhaustive `switch` will look like magic, and a candidate who does not know why `List.copyOf` differs from an unmodifiable view will lose points on a question that has nothing to do with design. Modules two and three exist to close that gap.

## Trade-offs when allocating the first minutes

| Choice | Gain | Cost | Choose it when |
| --- | --- | --- | --- |
| Long scoping, short code | Few surprises, clear tests | Less visible code | The prompt is open-ended, which is most of them |
| Short scoping, long code | More lines on the board | Rework at minute 25 | Never as a default; only if the interviewer fixes the scope |
| Diagram first | Shared picture early | Time not spent on code | The interviewer is whiteboard-driven; see [whiteboard diagrams and narration](/java-lld/whiteboard-diagrams-and-narration/) |
| Ask a question per decision | Assumptions confirmed | Looks slow if every question is trivial | The answer would change the model |

## Exercise: classify ten sentences

For each sentence write LLD, HLD or Both, plus one line saying which part would be checked by running code in one process.

1. "Shard the bookings table by venue so one venue's load cannot slow the others."
2. "A seat can be held by only one customer, and a hold expires after five minutes."
3. "Choose a replication factor of three for the event log."
4. "Make `Money` refuse to add two different currencies."
5. "Two app servers receive the same checkout request; exactly one order may exist."
6. "Callers must tell 'seat already taken' apart from 'seat does not exist'."
7. "Put a CDN in front of the venue map images."
8. "A limiter admits at most 100 requests per client per minute inside one process."
9. "Decide the number of notification workers and what happens when their queue fills."
10. "Pick a relational database or a document store for tickets."

Acceptance criteria: every answer has a reason of one line; any "Both" names the LLD half and the HLD half separately; you can explain the difference between sentence 8 and the same sentence with "across the whole cluster" added.

<details class="knowledge-check">
<summary>Check your classification</summary>

1. **HLD.** Sharding needs several nodes and a data store; no single-process test can show it.
2. **LLD.** A uniqueness rule plus a time rule; a class can enforce it and a test with a fake clock can break it. Across several servers it also needs a database constraint, which is why the production boundary is stated.
3. **HLD.** Replication is a cluster property.
4. **LLD.** A constructor or method contract that a unit test can assert.
5. **Both.** LLD half: `placeOrder` returns a typed result for "already exists" instead of throwing or returning null. HLD half: a stored idempotency key with a unique constraint decides the winner across servers, because an in-process lock cannot.
6. **LLD.** An API contract: two distinguishable failure results, tested directly.
7. **HLD.** A delivery network is infrastructure.
8. **LLD.** One process, one guard, a fake clock for the minute window. With "across the whole cluster" it becomes Both, because shared counters need a store.
9. **Both.** LLD half: a bounded queue with a stated overflow policy and a test of it. HLD half: how many workers the downstream service can take.
10. **HLD.** A technology choice with no in-process invariant.

Scoring yourself: nine or ten correct reasons means you can move on; five to eight means re-read the boundary test; below five, redo the exercise after the walkthrough lesson.

</details>

**Takeaway:** LLD is the part of a design that one process, one compiler and one test suite can check. Fix the scope first, own each invariant with a named type, finish a small compiling core, and say aloud where the in-process guarantee stops.

Evidence: this lesson has no runnable example of its own; the scope sheet it describes is implemented in [ScopeSheet.java](/examples/java-lld/src/main/java/lld/m01/walkthrough/ScopeSheet.java) and tested in the walkthrough lesson. Related: [what comes next](/java-lld/java-21-baseline-and-project-layout/).

## References

[^roadmap]: Oracle, [Oracle Java SE Support Roadmap](https://www.oracle.com/java/technologies/java-se-support-roadmap.html), as retrieved: states that "Java SE 8, 11, 17, 21, and 25 are LTS releases", and lists releases 12 to 16 and 18 to 20 as non-LTS.
[^jdk21]: OpenJDK, [JDK 21](https://openjdk.org/projects/jdk/21/), as retrieved: "JDK 21 reached General Availability on 19 September 2023" and the feature list including 431 Sequenced Collections, 440 Record Patterns, 441 Pattern Matching for switch and 444 Virtual Threads.
[^jeps]: OpenJDK, [JEP 395: Records](https://openjdk.org/jeps/395) (final in Java 16) and [JEP 409: Sealed Classes](https://openjdk.org/jeps/409) (final in Java 17), the "Status" and "Release" fields of each page as retrieved.
