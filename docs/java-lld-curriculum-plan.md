# Java Low-Level Design curriculum plan

**Status: full scoped course implemented and reviewed.**
The approved scope is Java for
someone who already knows loops and functions, then complete in-process LLD;
backend frameworks are optional bridges. The production manifest is
`src/data/java-lld.ts`: **99 lessons, 14 sections, 13 case studios**. The original
85-lesson inventory below is supplemented by the 14 gap-closure lessons in §14.
All 99 lessons have authored content and original diagrams. The Java 21 suite,
course reading flows, local artifact links, and source download pass local
validation. Only authored files receive reader links. The source register was link-checked
on 2026-10-24; additional Java learning resources were inspected on 2026-10-25.
A resolving link is not a claim that the full page was read. Authors must read
the cited sections before citing them.

Audience: a learner who can write loops and functions in any language and wants
to reach a defensible senior or principal Java LLD answer. The course teaches
Java and design together. It does not teach programming from zero.

## 1. Scope decisions

### 1.1 What "Java LLD" means here

Low-level design is the design of **code inside one process**: types,
ownership, invariants, state, contracts, concurrency inside the JVM, and tests.
High-level design (HLD) is the design of **services, storage, networks and
scale**. The two meet at a *boundary statement*: what the in-process design
guarantees, and what it hands to a database, queue or other node.

| Question | Java LLD (this course) | HLD (existing system-design core) |
| --- | --- | --- |
| Unit of design | Class, interface, package, aggregate | Service, datastore, queue, cache tier |
| Typical artifacts | Class sketch, state diagram, API signatures, runnable code, tests | Boxes-and-arrows, capacity estimates, data model, scaling plan |
| Correctness tools | Invariants, types, locks, atomics, Java memory model | Transactions, replication, idempotency, consensus |
| Failure model | Exceptions, interleavings, partial in-memory updates, JVM crash as a boundary | Network partitions, node loss, retries, unknown outcomes |
| Scale | Contention, algorithmic cost, memory | Throughput, partitioning, availability |
| Hand-off | Each case ends with a "production boundary" note linking to the HLD lesson | Not repeated here |

### 1.2 Tiers

Every lesson carries one tier so the beginner path and the senior path are
visible in the manifest.

| Tier | Meaning | Rule |
| --- | --- | --- |
| **F** Foundation | Beginner prerequisite Java or OOP semantics. Can be tested out with Gate G1. | Nothing in tier C may need a concept first taught outside F or C. |
| **C** Core | What a Java LLD interview actually exercises. | Required for readiness gates. |
| **D** Deep dive | Optional production or senior/principal material. | No gate depends on it, except the principal-bar variant of G7. |

### 1.3 Honest limits

- This does not promise coverage of any particular company's interview. It
  teaches transferable mechanisms and thirteen representative studios, then
  tests transfer on held-out prompts (§10).
- It deliberately avoids a catalogue of fifty similar systems. Each studio
  exists because it forces a different mechanism (§6.2).
- Readiness gates are proxies. A self-scored pass is evidence, not a guarantee.

### 1.4 Explicit exclusions

Spring or other DI frameworks, ORMs and JPA, reactive libraries, Kotlin/Android,
JVM garbage-collector tuning, bytecode and class-loading internals, JPMS,
annotation processing, mocking frameworks as a primary technique, and
microservice decomposition (HLD). Where a topic must be mentioned, the lesson
links out instead of teaching it.

## 2. Pinned baseline

| Decision | Value | Reason |
| --- | --- | --- |
| Language level | **Java 21**, compiled with `--release 21` | Oldest version that has final records, sealed types, pattern matching for `switch`, record patterns, sequenced collections and virtual threads, so one baseline covers the whole course. |
| Reference runtime | JDK 21 (LTS). Compatibility check on JDK 25 (LTS) for concurrency examples only | Oracle's roadmap lists 8, 11, 17, 21 and 25 as LTS. |
| Preview features | **None.** Compile without `--enable-preview` | A pinned course cannot teach APIs that change. |
| Build tool | Maven (single project, JUnit Jupiter only in core) | `mvn` 3.9.16 is present on the authoring machine. |
| Test framework | JUnit Jupiter 6.x; Maven Central showed 6.1.3 as latest on 2026-10-24; JUnit docs state Java 17+ at runtime | Authors pin the exact version in `pom.xml` and record it. |
| Dependencies in core examples | JUnit only. No Lombok, no mocking library, no DI framework | Keeps mechanisms visible. |

**Runtime requirement.** Planning found only JDK 26 on the authoring machine.
Production provisioned a separate real JDK 21 (Homebrew 21.0.13.0.2), without
changing the machine's global Java selection. `--release 21` on a newer runtime
is not a Java 21 execution: the example POM now enforces runtime `[21,22)`.
Authors record actual commands and runtime evidence. Newer-JDK comparisons are
optional and must never be described as executed unless actually run.

### Version-specific notes (state only these, only where relevant)

| Fact | Where it matters |
| --- | --- |
| Records final in 16 (JEP 395), sealed classes final in 17 (JEP 409), both usable on the baseline | M02, M04 |
| Pattern matching for `switch` (JEP 441) and record patterns (JEP 440) are final in 21 | M02, M05 visitor vs sealed switch |
| Sequenced collections arrive in 21 (JEP 431) | M03 |
| Virtual threads are final in 21 (JEP 444) | M09 |
| In 21, blocking inside `synchronized` pins a virtual thread to its carrier. JEP 491 (JDK 24) removes nearly all such pinning; some cases remain | M09 |
| Structured concurrency is preview in 21 (JEP 453) and still preview in 25 (JEP 505) and 26 (JEP 525) | M09: named only, not taught |
| Scoped values are preview in 21 (JEP 446) and final in 25 (JEP 506) | M09: named only |
| Unnamed variables and patterns (`_`) are preview in 21 and final in 22 (JEP 456) | Use named variables in all examples |
| Flexible constructor bodies are final in 25 (JEP 513); on 21, code before `super(...)` is not allowed | M02 constructor validation in subclasses |

Anything else version-specific must be checked against the matching JEP or JLS
before it is written.

## 3. Module structure

Fourteen modules, 99 lessons. Tiers: 21 F, 71 C, 7 D. Section 14 supplies the
additional inventory rows; the manifest determines displayed lesson numbering.

| Module | Title | Lessons | Unlocks |
| --- | --- | ---: | --- |
| M01 | Orientation and tooling | 4 | Everything |
| M02 | Java semantics you must own | 12 | M03+ |
| M03 | Collections, ordering and cost | 5 | Gate G1 |
| M04 | Domain modeling, invariants and UML | 8 | Cases A |
| M05 | Responsibility, SOLID and patterns | 17 | Cases A |
| M06 | API contracts and first tests | 7 | Cases A |
| M07 | Time, money and units | 4 | Gate G2, Cases A |
| M08 | Memory model and synchronization | 10 | Cases B, C |
| M09 | Concurrent execution beyond locks | 5 | Gate G3 |
| M10 | Verifying invariants and concurrency | 4 | Cases B, C |
| M11 | Persistence and transaction boundaries | 5 | Gate G4, Cases B |
| M12 | Case studios A: rules and lifecycle | 5 | Gate G5 |
| M13 | Case studios B: consistency and concurrency infrastructure | 8 | Gate G5 |
| M14 | Mock interviews and readiness | 5 | Gates G6, G7 |

Learners may take Cases A (M12) once M01–M07 are complete, before starting M08,
except the elevator (12.04), which also needs 08.01 and 08.09. Cases B need M08,
M10 and M11 lessons as listed in §6.4. The numbering is the default order,
not a lock.

## 4. Lesson inventory

Columns: **ID**, **slug** (becomes the route segment), **title** (exact manifest
title), **tier**, **core mechanism** (the one idea the lesson must make
executable), **deliverable** (what the learner produces and can verify).

### M01. Orientation and tooling

Sources: JDK Release Roadmap pages, Maven guide, JUnit user guide (§12).

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 01.01 | `lld-scope-and-the-interview-loop` | What a Java LLD interview tests | F | LLD vs HLD boundary; the artifacts a 45-minute session can produce | Classify 10 prompt sentences as LLD, HLD or both, each with a one-line reason |
| 01.02 | `java-21-baseline-and-project-layout` | The Java 21 baseline and project layout | F | `--release 21`, no preview, package-per-lesson layout, how to record the runtime | Green `mvn test` on the starter project; recorded `java -version` |
| 01.03 | `first-tests-with-junit` | First tests with JUnit | F | Jupiter lifecycle, `assertEquals`/`assertThrows`, test naming, arrange-act-assert, parameterized tests | A test class with 8 behaviors, 2 parameterized, for a toy `Counter` |
| 01.04 | `the-design-walkthrough-protocol` | The eight-stage design walkthrough | C | Ordered stages (scope, model, invariants, states, API, main flow, concurrency/failure, tests/extensions) and the artifact each produces | Filled template for a toy "coat-check desk" prompt |

### M02. Java semantics you must own

Sources: JLS ch. 4, 5, 8, 11, 12, 14 anchors; `Object`, `Record`, `Enum`, `Throwable` API; Oracle generics and exceptions tutorials (§12).

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 02.01 | `values-references-and-the-heap` | Values, references and the heap | F | Variables hold primitives or references; arguments are copied; aliasing | Reference diagram plus a test that exposes an aliasing bug and the copy that fixes it |
| 02.02 | `classes-construction-and-initialization-order` | Classes, construction and initialization order | F | Field initializers, constructors, static init order; `this` escape; calling overridable methods from constructors | Written init-order trace for a 3-class hierarchy; fix of a constructor that observes a half-built object |
| 02.03 | `encapsulation-immutability-and-defensive-copies` | Encapsulation, immutability and defensive copies | F | `final` fields, copying on the way in and out, `List.copyOf` vs unmodifiable views | Immutable `Schedule` with a test that mutating the source list cannot change it |
| 02.04 | `identity-equality-and-hashcode` | Identity, equality and hashCode | F | `==` vs `equals`; the equals/hashCode contract; what a hash lookup does with a mutated key | Correct value class plus a test that a broken variant loses a `HashSet` entry |
| 02.05 | `records-enums-and-sealed-types` | Records, enums and sealed types | F | Records as transparent data carriers with canonical-constructor validation; enums as closed sets; sealed hierarchy with exhaustive `switch` | Sealed `Command` hierarchy; adding a variant makes the `switch` fail to compile |
| 02.06 | `interfaces-inheritance-and-dynamic-dispatch` | Interfaces, inheritance and dynamic dispatch | F | Overloading chosen at compile time, overriding at run time; default methods; fragile base class | Dispatch table for 6 calls (predicted, then run); one inheritance design rewritten as delegation |
| 02.07 | `generics-bounds-and-type-erasure` | Generics, bounds and type erasure | F | Parameterized types, bounded types, wildcards (producer/consumer rule), erasure consequences, raw types | Typed `Repository<ID, E>`; explanation of three compile errors |
| 02.08 | `exceptions-and-try-with-resources` | Exceptions and try-with-resources | F | Checked vs unchecked, unwinding, `finally`, close order, suppressed exceptions | Resource wrapper with failing `close`; test asserting both the primary and suppressed exception |

### M03. Collections, ordering and cost

Sources: `Collection`, `List`, `Map`, `HashMap`, `TreeMap`, `PriorityQueue`, `LinkedHashMap`, `Comparator`, `SequencedCollection` API; JEP 431; Oracle collections tutorial.

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 03.01 | `collection-contracts-and-unmodifiable-views` | Collection contracts and unmodifiable views | F | What `List`/`Set`/`Map`/`Queue`/`Deque` promise; immutable factory vs view of a mutable list; sequenced collections | Choose-a-collection table for 8 requirements, each with the contract it relies on |
| 03.02 | `hash-tables-and-mutable-keys` | Hash tables and mutable keys | F | Hash, bucket, `equals` probe, load factor and resize; why mutating a key after insertion loses it | Failing-then-fixed test for a mutable key; amortized-cost explanation |
| 03.03 | `ordering-comparators-and-sorted-collections` | Ordering, comparators and sorted collections | F | `Comparable`/`Comparator` contract; `TreeMap` treats `compare == 0` as equal; deterministic tie-breaks | Leaderboard with deterministic tie-break and a test where a naive comparator drops an entry |
| 03.04 | `queues-deques-and-priority-queues` | Queues, deques and priority queues | F | Array-backed deque; binary heap; iteration order is not sorted order; no decrease-key so use lazy deletion; sequence number for FIFO ties | Task queue with FIFO ties and lazy cancellation, tested |
| 03.05 | `access-order-iteration-and-fail-fast-iterators` | Access order, iteration and fail-fast iterators | C | `LinkedHashMap` access order and `removeEldestEntry`; modification counter and `ConcurrentModificationException` (best effort); safe removal | Single-threaded LRU in under 30 lines with tests; reproduced and fixed iterator failure |

### M04. Domain modeling and invariants

Sources: Fowler value-object and anemic-model pages; Vernon aggregate papers; `Objects`, `Optional` API (§12). Cross-link: `/system/learn/requirements-and-invariants/`, `/system/learn/keys-constraints-and-invariants/`.

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 04.01 | `from-requirements-to-a-model` | From requirements to a model | C | Extracting nouns, verbs, rules; separating entities from attributes; scope sheet with non-goals | Scope sheet (≤6 requirements, ≥3 non-goals) and candidate list for the coat-check drill |
| 04.02 | `entities-value-objects-and-identity` | Entities, value objects and identity | C | Identity vs value; typed IDs as records; equality by id vs by fields | Model with typed IDs and equality tests for each type |
| 04.03 | `invariants-and-illegal-states` | Invariants and illegal states | C | Constructors/factories as gatekeepers; sealed variants instead of flag combinations; class invariant statement | Boolean-flag class refactored to sealed states; 5 invariant tests |
| 04.04 | `aggregates-and-ownership` | Aggregates and ownership | C | Aggregate root as consistency boundary; reference other aggregates by ID; who may mutate what | Ownership diagram; two designs of one prompt compared on which invariants each can enforce |
| 04.05 | `state-machines-and-legal-transitions` | State machines and legal transitions | C | States, events, guards, terminal states; transition table vs methods; preview of the State pattern | State diagram plus table-driven implementation with illegal-transition tests |
| 04.06 | `commands-results-and-domain-events` | Commands, results and domain events | C | Command methods returning a sealed result vs throwing; events recorded as data and published after the state change | `Reservation` aggregate that returns results and exposes pulled events |

### M05. Responsibility, SOLID and patterns

SOLID is taught as trade-offs against a change that actually happens, not as
rules. Every lesson must include a case where applying the principle makes the
design worse.

Sources: Parnas modularization paper; Liskov and Wing; Fowler injection and test-double pages; JEP 441; `Collection` API optional-operation wording (§12).

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 05.01 | `cohesion-coupling-and-srp` | Cohesion, coupling and the single-responsibility principle | C | Change axes and information hiding; "reason to change" as a heuristic, and over-splitting as its failure | Split a god class, and write down one split you rejected and why |
| 05.02 | `ocp-and-extension-points` | The open-closed principle and extension points | C | Adding a type vs editing a `switch`; closed sealed hierarchy as the deliberate alternative; speculative extension cost | Add one pricing rule two ways; compare files touched and compile-time safety |
| 05.03 | `liskov-isp-and-behavioral-contracts` | Liskov substitution, interface segregation and behavioral contracts | C | Subtypes must keep preconditions, postconditions and invariants; optional operations as a design smell; narrow role interfaces | Reusable contract-test suite run against two implementations |
| 05.04 | `dependency-inversion-and-seams` | Dependency inversion and seams | C | Domain owns the interface; constructor injection; composition root; static/global state blocks tests | Wiring diagram and a `main` composition root that swaps in a fake clock |
| 05.05 | `composition-delegation-and-strategy` | Composition, delegation and strategy | C | Delegation over inheritance; policy object vs `Function`; when a lambda is enough | Allocation policy with three strategies, tested; note on one place a lambda was enough |
| 05.06 | `construction-factories-and-builders` | Construction, factories and builders | C | Static factories, builder for many optional parameters, validation at `build()`; when neither is warranted | Validated immutable config builder plus an immutability test |
| 05.07 | `observer-and-event-listeners` | Observer and event listeners | C | Callback registration, re-entrancy, listener failure isolation, delivery thread, leaks | Event bus where one failing listener cannot block others; re-entrant unsubscribe test |
| 05.08 | `decorator-chain-and-pipelines` | Decorators, chains and pipelines | C | Wrapping one interface; order sensitivity; short-circuiting | Handler chain (validate, limit, log) with a test that reordering changes the result |
| 05.09 | `command-visitor-and-the-pattern-budget` | Command, visitor and the pattern budget | C | Command for undo/queue; visitor vs sealed `switch` on 21; singleton as hidden global; a decision checklist ("what change does this pattern absorb?") | Undo stack for a text buffer; pattern worksheet applied to four earlier designs, rejecting at least one pattern |

### M06. API contracts and first tests

Sources: `Objects`, `Optional`, `AutoCloseable` API; JUnit user guide; Fowler test-double and "mocks aren't stubs" (§12). Cross-link: `/system/learn/api-contracts-and-validation/`, `/system/learn/errors-and-retry-contracts/`, `/system/learn/idempotent-consumers/`, `/deployments/testing-boundaries-and-a-practical-test-portfolio/`.

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 06.01 | `public-api-surface-and-minimal-interfaces` | Public API surface and minimal interfaces | C | Package-private by default; interface vs class exposure; not leaking mutable state; method names that state their effect | ≤6-method API with written contract for one studio |
| 06.02 | `preconditions-nulls-and-optional` | Preconditions, nulls and Optional | F | Fail fast with `requireNonNull`; illegal argument vs illegal state; `Optional` as return type only | Validation table for one class: input, check, exception type, test |
| 06.03 | `failure-atomicity-and-exception-guarantees` | Failure atomicity and exception guarantees | C | Validate then mutate; copy-then-commit; basic, strong, no-throw guarantee | Two-account transfer that leaves state unchanged when the second step fails; injected-failure test |
| 06.04 | `idempotent-commands-and-request-ids` | Idempotent commands and request IDs | C | Same request ID returns the same result; dedupe-store lifecycle; what in-process dedupe cannot survive | Idempotent in-memory `charge`; retry tests including concurrent duplicate (deferred to M08 for the concurrent half) |
| 06.05 | `evolving-an-api-without-breaking-callers` | Evolving an API without breaking callers | D | Source vs binary compatibility; default methods; sealed types close extension; deprecation | Compatibility matrix for five kinds of change |
| 06.06 | `fakes-stubs-and-seams-without-mock-sprawl` | Fakes, stubs and seams without mock sprawl | C | Test-double kinds; in-memory fake vs interaction mock; state vs behavior verification | A mock-heavy test rewritten against a fake; list of what each version breaks on |
| 06.07 | `table-driven-and-state-machine-tests` | Table-driven and state-machine tests | C | Exhaustive state×event matrix; boundaries and equivalence classes; error-path coverage | Full transition matrix test for a small machine |

### M07. Time, money and units

Sources: `java.time` package, `Clock`, `Instant`, `ZonedDateTime`, `BigDecimal`, `Currency` API; IANA tz database; ISO 4217 maintenance agency (§12).

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 07.01 | `instants-durations-dates-and-zones` | Instants, durations, dates and zones | C | `Instant` vs `LocalDateTime` vs `ZonedDateTime`; `Duration` vs `Period`; DST gaps and overlaps; store instants, convert at the edge | Billing-boundary calculator with a DST-crossing test |
| 07.02 | `clocks-as-dependencies-and-monotonic-time` | Clocks as dependencies and monotonic time | C | Injected `Clock`; elapsed time via `System.nanoTime` is monotonic, wall time is not; fixed and adjustable test clocks | Expiry class tested with no sleeps |
| 07.03 | `money-minor-units-and-bigdecimal` | Money: minor units and BigDecimal | C | `long` minor units vs `BigDecimal`; scale vs precision; `equals` vs `compareTo`; `RoundingMode`; `Math.addExact` | `Money` record with same-currency invariant and overflow test |
| 07.04 | `allocation-rounding-and-conservation` | Allocation, rounding and conservation | C | Splitting an amount by weights with a deterministic remainder rule; conservation invariant (parts sum to whole) | `allocate(Money, weights)` plus a randomized conservation test with a logged seed |

### M08. Memory model and synchronization

The center of senior Java LLD. Every lesson names the exact JLS or API sentence
that justifies each fix, and separates a *data race* (memory-model defect) from
a *race condition* (logic defect).

Sources: JLS §17.1, 17.2, 17.4.1–17.4.5, 17.5, 17.6, 17.7, §8.3.1.4; `java.util.concurrent` package summary (memory-consistency properties); `ReentrantLock`, `Condition`, atomic, `ConcurrentHashMap`, `BlockingQueue`, `Semaphore` API; JSR-133 FAQ; Lea cookbook; Shipilëv (§12). Cross-links: `/os/data-races-and-happens-before/`, `/os/atomics-memory-order-and-safe-publication/`, `/os/mutexes-spinlocks-and-futexes/`, `/os/condition-variables-and-bounded-queues/`, `/os/deadlocks-livelocks-and-starvation/`, `/os/semaphores-and-resource-limits/`, `/os/processes-threads-and-context-switches/`.

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 08.01 | `threads-lifecycle-and-the-execution-model` | Threads, lifecycle and the execution model | F | Start, join, daemon, uncaught exceptions; scheduling is nondeterministic | Bounded two-thread demo that loses updates, run with a timeout |
| 08.02 | `race-conditions-check-then-act-and-read-modify-write` | Race conditions: check-then-act and read-modify-write | C | Compound actions are not atomic even when each step is; invariant spans steps | Broken `reserve` with a forced-interleaving test and a diagnosis table |
| 08.03 | `synchronized-monitors-and-visibility` | Synchronized, monitors and visibility | C | Mutual exclusion plus unlock-then-lock happens-before; guard all accesses to a variable with one lock | Fixed version with the happens-before edge named per JLS 17.4.5 |
| 08.04 | `volatile-final-fields-and-safe-publication` | Volatile, final fields and safe publication | C | Volatile write-then-read ordering; volatile does not make compound actions atomic; final-field guarantee; publication idioms | Broken lazy initialization and three fixes ranked by cost and clarity |
| 08.05 | `the-java-memory-model-in-practice` | The Java memory model in practice | C | Happens-before, data race definition, sequential consistency for race-free programs; Java does not give C-style undefined behavior but still weak guarantees; `long`/`double` tearing without `volatile` | Happens-before worksheet: 6 snippets, each with edge or "none" and the JLS rule |
| 08.06 | `locks-conditions-and-lock-ordering` | Locks, conditions and lock ordering | C | `ReentrantLock`, `tryLock`, `Condition` await in a loop, fairness cost, read-write lock limits | Bounded buffer with `Lock`/`Condition`; lock-ordering diagram |
| 08.07 | `atomics-cas-and-retry-loops` | Atomics, compare-and-set and retry loops | C | `compareAndSet` retry loops, ABA, `LongAdder` for counters; two atomics cannot protect a two-field invariant | State held as one immutable snapshot in an `AtomicReference`; counterexample with two atomics |
| 08.08 | `concurrent-collections-and-compound-actions` | Concurrent collections and compound actions | C | `ConcurrentHashMap` `compute`/`merge`; weakly consistent iterators; callback must be short and not touch the map; copy-on-write cost | Per-key counter with `merge`; failing `containsKey`-then-`put` variant |
| 08.09 | `blocking-queues-semaphores-and-backpressure` | Blocking queues, semaphores and backpressure | C | Bounded `BlockingQueue` as backpressure; `Semaphore` permits; shutdown signal | Bounded worker pipeline with clean shutdown and timeout-guarded tests |
| 08.10 | `deadlock-livelock-starvation-and-contention` | Deadlock, livelock, starvation and contention | C | Four deadlock conditions; global lock ordering; `tryLock` back-off; calling foreign code under a lock; lock striping | Reproduced two-lock deadlock, read from a thread dump, fixed by ordering |

### M09. Concurrent execution beyond locks

Sources: `Thread`, `Thread.Builder`, `ExecutorService`, `Executors`, `ScheduledThreadPoolExecutor`, `CompletableFuture` API; JEP 444, 491, 506, 505/525; Oracle virtual-threads guide (§12). Cross-links: `/os/signals-cancellation-and-shutdown/`, `/networking/backpressure-and-bounded-concurrency/`, `/system/learn/workers-and-bounded-concurrency/`.

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 09.01 | `interruption-cancellation-and-timeouts` | Interruption, cancellation and timeouts | C | Cooperative interrupt flag; restoring it; `Future.cancel` semantics; timeouts that do not leave work running | Cancellable task with a test for prompt shutdown and a documented non-cancellable region |
| 09.02 | `executors-bounded-queues-and-rejection` | Executors, bounded queues and rejection | C | Pool size, queue bound, rejection policy; `shutdown` vs `shutdownNow`; scheduled executor | Executor configuration table with the behavior of each rejection policy demonstrated |
| 09.03 | `futures-and-completablefuture-composition` | Futures and CompletableFuture composition | D | Stage composition, which thread runs a stage, exception propagation, timeouts | Pipeline with a failure path and an explicit executor, plus when a blocking version is clearer |
| 09.04 | `virtual-threads-and-their-limits` | Virtual threads and their limits | D | Mounting on carrier threads; never pool them; limit concurrency with a semaphore; pinning on 21 vs 24+; CPU-bound work gains nothing; `ThreadLocal` cost; preview status of structured concurrency | Same I/O-style task on platform pool vs virtual-thread executor, with a semaphore limit and a pinning note per JDK version |
| 09.05 | `reviewing-a-concurrent-design` | Reviewing a concurrent design | C | Thread-safety strategies (confinement, immutability, guarded state); documenting safety level; a review checklist | Written thread-safety notes and defect list for three given designs |

### M10. Verifying invariants and concurrency

Sources: JUnit user guide; `RandomGenerator` API; Hughes QuickCheck paper; Herlihy and Wing; jcstress and JMH repositories (§12).

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 10.01 | `property-based-tests-for-invariants` | Property-based tests for invariants | C | Properties (conservation, idempotence, round trip) vs examples; seeded generators; manual shrinking | Reproducible-seed properties for `Money` and a reservation counter |
| 10.02 | `model-based-and-differential-testing` | Model-based and differential testing | C | Random command sequences run against the implementation and a trivial reference model; compare after each step | LRU cache checked against a naive list model over 10,000 seeded sequences |
| 10.03 | `testing-concurrent-code-honestly` | Testing concurrent code honestly | C | Latches and barriers force interleavings; repeated stress; `@Timeout`; invariant check after join; a pass is not proof | Deterministic test that fails the broken variant; stress test with its limits written down |
| 10.04 | `jcstress-and-measuring-what-you-claim` | jcstress and measuring what you claim | D | Outcome-based litmus tests for memory-model behavior; JMH for performance claims | Interpretation of a provided outcome table; optional local run |

### M11. Persistence and transaction boundaries

The point is the *boundary*: what a Java lock or atomic can promise inside one
JVM, and what only a database constraint, conditional update or idempotency key
can promise across crashes and instances. SQL is shown at the shape level; no
ORM.

Sources: PostgreSQL isolation, explicit locking, range types/exclusion constraints, constraints docs; Stripe idempotency docs; IETF idempotency-key draft (draft, not standard) (§12). Cross-links: `/system/learn/transaction-boundaries/`, `/system/learn/isolation-and-anomalies/`, `/system/learn/locks-and-deadlocks/`, `/system/learn/connection-pools-and-database-limits/`, `/system/learn/timeouts-and-unknown-outcomes/`, `/system/learn/sagas-and-compensation/`.

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 11.01 | `repositories-aggregates-and-persistence-ports` | Repositories, aggregates and persistence ports | C | Port owned by the domain; load and save a whole aggregate; in-memory fake and a second adapter | Repository port with two implementations passing one contract-test suite |
| 11.02 | `in-process-atomicity-versus-database-transactions` | In-process atomicity versus database transactions | C | A lock covers one JVM and no crash; ACID covers one database commit; neither covers a second system | Table of 6 scenarios (crash mid-update, two instances, retry after timeout, etc.) naming who guarantees what |
| 11.03 | `conditional-updates-versioning-and-locks` | Conditional updates, versioning and locks | C | Version-checked write as compare-and-set; retry on conflict; row locks; unique and exclusion constraints as last-resort invariants | Simulated versioned store with competing writers and a retry policy |
| 11.04 | `dedupe-outbox-and-side-effects` | Dedupe tables, outbox and side effects | D | Idempotency-key table; writing the event in the same commit; at-least-once delivery | Sequence diagram and code shape showing where the LLD stops |
| 11.05 | `crash-recovery-and-partial-failure-in-lld` | Crash recovery and partial failure in LLD | D | Crash windows between steps; recoverable intermediate states; compensation vs rollback; what to say aloud | Crash-window table for a payment flow with the recovery rule for each |

### M12. Case studios A: rules and lifecycle

Each studio follows §6.1 and ends with a timed 45-minute rerun from a blank file.

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 12.01 | `case-parking-lot` | Case: a parking lot | C | Allocation and pricing as strategies; ticket as entity; clock-based fee | Runnable package, 10 tests, timed rerun |
| 12.02 | `case-vending-machine` | Case: a vending machine | C | State machine plus money; change-making with limited coin stock; failure-atomic dispense | Runnable package, transition-matrix test, timed rerun |
| 12.03 | `case-library-system` | Case: a library | C | Title vs copy; loan and hold aggregates; due dates and fines from a clock | Runnable package, invariant tests, timed rerun |
| 12.04 | `case-elevator-controller` | Case: an elevator controller | C | State machine plus dispatch policy; discrete-time simulation; one thread owns controller state | Runnable package, deterministic simulation tests, timed rerun |
| 12.05 | `case-chess-and-board-games` | Case: chess and board games | C | Piece behavior as data or polymorphism; pseudo-legal then legal moves; undo | Runnable package, move-generation tests, timed rerun |

### M13. Case studios B: consistency and concurrency infrastructure

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 13.01 | `case-inventory-reservations` | Case: inventory reservations | C | `available = onHand − reserved` invariant; all-or-nothing multi-SKU reserve with lock ordering; reservation expiry | Runnable package, forced-interleaving oversell test, timed rerun |
| 13.02 | `case-booking-and-holds` | Case: booking and holds | C | Half-open time intervals; overlap check; hold-then-confirm state machine | Runnable package, interval boundary tests, timed rerun |
| 13.03 | `case-payments-and-ledger` | Case: payments and a ledger | C | Payment state machine; idempotency key; balanced ledger entries; unknown outcome from a gateway port | Runnable package, ledger-balance property test, timed rerun |
| 13.04 | `case-expense-splitting` | Case: expense splitting | C | Split strategies; allocation with conservation; per-member net balances sum to zero | Runnable package, conservation property tests, timed rerun |
| 13.05 | `case-in-memory-cache` | Case: an in-memory cache | C | LRU via ordered map under a lock; TTL by clock; one loader per key | Runnable package, model-based test, timed rerun |
| 13.06 | `case-rate-limiter` | Case: a rate limiter | C | Token bucket with lazy integer-time refill; per-key atomic state; key eviction | Runnable package, fake-clock tests, timed rerun |
| 13.07 | `case-job-scheduler` | Case: an in-process job scheduler | C | Time-ordered queue with sequence tie-break; timed wait and re-wait on earlier insert; cancellation; shutdown | Runnable package, deterministic clock tests, timed rerun |
| 13.08 | `case-notification-dispatch` | Case: notification dispatch | C | Channel ports; preferences; retry decorator; dedupe by notification ID; bounded queue | Runnable package, failure-injection tests, timed rerun |

### M14. Mock interviews and readiness

| ID | Slug | Title | T | Core mechanism | Deliverable |
| --- | --- | --- | - | --- | --- |
| 14.01 | `rubric-and-scoring` | The scoring rubric | C | Seven dimensions scored 0–4 with written anchors; critical dimensions; fatal faults | One past studio scored against the rubric with evidence quoted |
| 14.02 | `timed-mock-protocol-and-time-budgets` | Timed mock protocol and time budgets | C | 45- and 60-minute budgets; what to cut when behind; transcript recording | Two timed mocks on studio prompts, scored |
| 14.03 | `whiteboard-diagrams-and-narration` | Whiteboard diagrams and narration | C | Diagram order (§7.2); what to omit; narrating a decision while drawing | Two diagram-only runs of a studio in 10 minutes each |
| 14.04 | `tradeoff-prompts-and-failure-review` | Trade-off prompts and failure review | C | Answer shape: option, constraint, consequence, condition to reverse; catalogue of failure modes; transcript review loop | Written answers to 10 trade-off prompts; failure log from three mocks |
| 14.05 | `readiness-gates-and-the-senior-principal-bar` | Readiness gates and the senior/principal bar | C | Final gate procedure; what changes at senior/principal (production boundary, evolution, review of others' designs) | Completed G6, and G7 if targeting senior or principal |

## 5. Dependency summary (modules)

```mermaid
graph LR
  M01 --> M02 --> M03 --> M04 --> M05 --> M06 --> M07
  M07 --> M12
  M03 --> M08
  M06 --> M08
  M08 --> M09 --> M10
  M08 --> M11
  M10 --> M13
  M11 --> M13
  M12 --> M14
  M13 --> M14
```

M08 technically requires only M02, M03 and M06, so a learner may skip ahead to
concurrency if they accept missing domain vocabulary. The default order keeps
domain modeling first because every concurrency example needs an invariant to
protect.

## 6. Case studios

### 6.1 Fixed studio template (nine stages, S0–S8)

| Stage | Output | Time on first pass |
| --- | --- | --- |
| S0 Clarify and scope | ≤6 requirements, ≥3 explicit non-goals, assumptions list | 10 min |
| S1 Model | Entities, value objects, owner of each | 15 min |
| S2 API and contract | ≤8 public methods with preconditions, results, thread-safety statement | 15 min |
| S3 State and invariants | State diagram if stateful; invariant list, each tagged with the enforcing type/method | 15 min |
| S4 Core mechanism | The studio's distinctive algorithm or policy; a pattern only if S3 shows a real change axis | 45 min |
| S5 Concurrency and failure | What is shared, which guard, what happens when a step fails; one forced-interleaving test | 30 min |
| S6 Tests | Contract, table-driven, one property or model test where listed | 30 min |
| S7 Extensions | Two realistic follow-ups, each with what it breaks | 10 min |
| S8 Production boundary | Two sentences on what changes with a database or several nodes, with link to the HLD lesson | 5 min |

At least four **trade-off prompts** per studio are written in the lesson as
prompts first, with the model answer hidden in a `knowledge-check` block.
Time budgets above are guidance for the learner's first pass.

### 6.2 Bounded scope per studio

| Studio | In scope | Out of scope | Distinctive mechanism (why it is here) | Key invariants | Concurrency stance |
| --- | --- | --- | --- | --- | --- |
| Parking lot | One lot, levels, three vehicle sizes, assign, ticket, exit, tiered fee | Payments, plate recognition, reservations, many lots | Policy objects for allocation and pricing; clock-driven fee | ≤1 active ticket per spot; fee never negative and non-decreasing in duration; a ticket exits once | One lock per lot; why finer locks are optional |
| Vending machine | Slots with stock, fixed denominations, select, dispense, change, cancel | Card payment, telemetry, restock UI | State machine with money; limited coin inventory; refund on dispense failure | Money in = value dispensed + change + retained; stock ≥ 0 | Single user; serialize commands |
| Library | Titles, copies, members, loan, return, due date, fine, FIFO holds | Search, RFID, inter-library loan | Identity of title vs copy; aggregate boundaries; time rules | ≤1 active loan per copy; loans ≤ member limit; holds are FIFO | Lock per title; discuss alternatives |
| Elevator | One bank, N cars, M floors, hall and cabin calls, dispatch, door/movement states, tick simulation | Real hardware, multi-bank, optimality proofs | State machine plus scheduling policy; confinement of state to one thread | Doors open ⇒ not moving; no request lost; direction rule | Requests enter a queue; one controller thread owns state |
| Chess and board games | Chess piece moves, turns, captures, check, checkmate; tic-tac-toe as warm-up | Engine/AI, clocks, draw rules, PGN. Castling, en passant and promotion are S7 extensions | Data vs polymorphism for piece rules; pseudo-legal vs legal; undo | One king per side; a move may not leave own king in check; turns alternate | None (turn-based); one lock per game if shared |
| Inventory | Per-SKU stock, reserve, commit, release, adjust, expiry | Multi-warehouse routing, forecasting | Invariant over several counters; all-or-nothing multi-key reserve | `available = onHand − reserved`; never negative; expired holds released | Per-SKU lock ordered by SKU; compare conditional update in M11 |
| Booking | Resources with half-open time intervals, hold, confirm, cancel, hold expiry | Payment, search, dynamic pricing | Interval overlap; hold-confirm lifecycle | No overlapping confirmed bookings per resource | Per-resource lock; compare exclusion constraint |
| Payments | Authorize, capture, refund, idempotency key, double-entry ledger, gateway port | PCI scope, networks, FX, reconciliation batches | Unknown outcomes; idempotency; ledger balance | Debits = credits per transaction; a key maps to one outcome; legal transitions only | Per-payment lock; durability handed to M11 |
| Expense splitting | Groups, equal/exact/percent splits, per-member net balance, settle | Multi-currency, optimal debt minimization | Money allocation with conservation; split strategies | Parts sum to whole; net balances sum to zero | Per-group lock |
| Cache | Bounded in-process LRU with TTL and `getOrCompute` | Distributed cache, write-behind | Ordered map under a lock vs concurrent map; single loader per key | Size ≤ capacity; no read returns past TTL; one loader per key | Lock vs striping trade-off |
| Rate limiter | Per-key token bucket, fixed window comparison, retry-after | Distributed limiting (HLD) | Lazy refill with integer time; atomic per-key state; key eviction | 0 ≤ tokens ≤ capacity; admitted ≤ capacity + rate × elapsed | Per-key lock or immutable state in `AtomicReference` |
| Job scheduler | Delayed, fixed-rate and fixed-delay tasks, cancel, bounded workers, shutdown | Cron parsing, persistence, distribution | Time-ordered queue, timed wait, tie-break, cancellation | Never runs before due time; at most once per trigger; none after shutdown | Lock and `Condition` on one queue; compare JDK scheduled executor |
| Notification dispatch | Channel ports, preferences, templates (plain), retry, dedupe, bounded async queue | Real providers, delivery receipts at scale | Failure isolation, retry decorator, idempotency | One send per notification ID unless retried; status legal transitions | Bounded queue with worker pool |

### 6.3 Tradeoff prompts (minimum set; lesson authors add one more per studio)

| Studio | Prompts |
| --- | --- |
| Parking lot | Nearest spot vs best fit: which invariant or metric decides? Spot size as an enum vs a set of capabilities. One global lock vs one per level: what does each cost? |
| Vending machine | State pattern vs a transition table. When is greedy change-making correct, and when is it not? The motor fails after money is accepted: what is the state? |
| Library | Is `Loan` its own aggregate? Compute fines on read or store them? Who gets a returned copy first? |
| Elevator | Central dispatcher vs per-car decisions. How can a far request starve? Tick-driven vs event-driven simulation. |
| Chess | Class per piece vs a sealed type with a `switch`. Copy the board vs make/unmake a move. Where does check detection live? |
| Inventory | Pessimistic lock vs optimistic version here. Release expired holds lazily or by sweeper. Partial fulfilment or all-or-nothing? |
| Booking | Linear scan vs sorted map floor/ceiling lookup. Per-resource lock vs global. What if the clock jumps? |
| Payments | Retry after a timeout: what is safe? Ledger entries vs a mutable balance. Synchronous vs asynchronous confirmation. |
| Expense splitting | Store expenses or store balances? Who receives the rounding remainder, and is the rule deterministic? Why is minimizing transfers harder than keeping them correct? |
| Cache | Strict vs approximate LRU. Is a failed load cached? One lock vs striped locks. |
| Rate limiter | Token bucket vs fixed vs sliding window: which burst behavior is wanted? Why not `currentTimeMillis`? Per-key lock vs CAS. |
| Scheduler | One timer thread vs a pool. Fixed-rate vs fixed-delay when a task runs long. What if a new earliest task arrives while waiting? |
| Notification | At-least-once vs at-most-once. Retry in memory or persisted? One slow channel: how is the rest protected? |

### 6.4 Case dependency map

Required lessons before each studio (beyond M01–M03, which everything assumes):

| Studio | Required lessons | Studio prerequisites |
| --- | --- | --- |
| 12.01 Parking lot | 04.01–04.04, 05.05, 06.01, 06.06, 07.01–07.02 | None |
| 12.02 Vending machine | 04.03, 04.05, 04.06, 06.03, 06.07, 07.03 | 12.01 |
| 12.03 Library | 04.04, 05.01, 07.01–07.02 | 12.01 |
| 12.04 Elevator | 04.05, 05.05, 06.07, 08.01, 08.09 (queue only) | 12.02 |
| 12.05 Chess | 02.05, 05.05, 05.09, 06.07 | 12.02 |
| 13.01 Inventory | 08.02–08.05, 08.08, 08.10, 11.02–11.03 | 12.01 |
| 13.02 Booking | 07.01, 08.06, 11.03 | 13.01 |
| 13.03 Payments | 06.03, 06.04, 07.03, 10.01, 11.02, 11.04–11.05 | 12.02, 13.01 |
| 13.04 Expense splitting | 07.03–07.04, 10.01 | 12.03 |
| 13.05 Cache | 03.05, 08.06, 08.08, 09.02, 10.02 | 12.01 |
| 13.06 Rate limiter | 07.02, 08.07, 10.03 | 13.05 |
| 13.07 Scheduler | 03.04, 07.02, 08.06, 09.01–09.02, 10.03 | 13.05 |
| 13.08 Notification | 05.07, 05.08, 06.04, 08.09, 09.01 | 13.03, 13.07 |

```mermaid
graph LR
  P[12.01 Parking] --> V[12.02 Vending]
  P --> L[12.03 Library]
  V --> E[12.04 Elevator]
  V --> C[12.05 Chess]
  P --> I[13.01 Inventory]
  I --> B[13.02 Booking]
  V --> Y[13.03 Payments]
  I --> Y
  L --> S[13.04 Splitting]
  P --> K[13.05 Cache]
  K --> R[13.06 Rate limiter]
  K --> J[13.07 Scheduler]
  Y --> N[13.08 Notification]
  J --> N
```

Recommended order is the numbering. The two families that need M08+ are I, B, Y, K, R, J, N.

## 7. Diagrams and whiteboard sequence

### 7.1 Diagram types

All diagrams are original SVG, per the project's existing figure contract
(white background, `#111`, at most two neutral grays, no gradients or external
assets, explicit dimensions, accessible alt text and caption, full-size link).

| Code | Type | Used for |
| --- | --- | --- |
| D1 | Object-and-reference (stack, heap) | M02 aliasing, immutability, defensive copies |
| D2 | Class/ownership with a legend (solid arrow "uses", labeled edge "owns") | M04–M06, all studios |
| D3 | State diagram with guards | M04.05, M06.07, vending, elevator, booking, payments |
| D4 | Sequence diagram | Main flow per studio; idempotent retry; outbox |
| D5 | Two-thread interleaving timeline with lock regions and happens-before edges | All of M08, M10.03 |
| D6 | Hash-table bucket diagram | M02.04, M03.02 |
| D7 | Aggregate-boundary diagram | M04.04, M11.01 |
| D8 | Port/dependency diagram (arrows toward the abstraction) | M05.04, M11.01 |
| D9 | Time-interval axis (half-open) | M07.01, booking, scheduler |
| D10 | Decision tree | Pattern budget, collection choice, lock vs atomic vs queue |
| D11 | Crash-window timeline | M11.02, M11.05, payments |

Each lesson needs at least one diagram that explains a mechanism, not a
decorative one.

### 7.2 Whiteboard sequence (taught in 01.04, drilled in 14.03)

| Step | Draw | Say |
| --- | --- | --- |
| 1 | Scope box: 3–6 requirements, non-goals | "This is in; this is out; I will assume X." |
| 2 | Entity and value boxes with "owns" edges | "Aggregate root is this because it enforces this invariant." |
| 3 | Invariant list beside boxes | "These must always hold; each is enforced here." |
| 4 | State diagram for each lifecycle entity | "Illegal transitions fail like this." |
| 5 | API signatures (≤8) | "Callers get this result; failures look like this." |
| 6 | One sequence diagram for the main flow | "Walk through the happy path." |
| 7 | Overlay on the sequence: shared state, guard, failure point | "Here two callers can interleave; this guard prevents it." |
| 8 | Test list and extension notes | "These tests prove the invariants; extension X changes Y." |

## 8. Code and testing conventions

**Project.** One Maven project at `public/examples/java-lld/` (matches the
existing `public/examples/<collection>/` convention). Package
`lld.m<NN>.<slug-without-hyphens>` per lesson; studios under `lld.cases.<name>`.
Broken demonstrations live in `...demo` packages and are not part of the default
test run; the fixed code has tests that must pass.

**Style.** Four-space indent. `final` classes by default; records for values;
no Lombok; no frameworks; no `System.out` in library code; no wildcard imports;
meaningful names over comments, with comments only for non-obvious reasons.

**Rules for examples.**
- Time comes from an injected `Clock`; elapsed time from `System.nanoTime`.
- Money is never `double`.
- Every concurrent example is bounded: join with timeout, `@Timeout`, executors
  shut down in `finally`, no unbounded queues.
- Randomized tests log their seed and accept it as a parameter.
- No `Thread.sleep` to wait for another thread; use latches, barriers or queues.
- Prefer forced-interleaving tests (hooks plus latches) over hoping a stress test
  hits the race; a stress test is secondary evidence, never proof.
- Examples state their thread-safety level in Javadoc.

**Tests.** JUnit Jupiter; test names describe behavior; arrange-act-assert;
`assertThrows` for contract violations; parameterized tests for tables;
contract-test abstract classes for multiple implementations; fakes over mocks.
Property tests are hand-rolled with a seeded `RandomGenerator` in the core path.
jqwik is optional: its documentation lists a minimum JUnit Platform of 1.14.4
(the JUnit 5 line), so compatibility with JUnit 6 is **unverified**. Run a
compatibility spike before any lesson depends on it; the fallback is the
hand-rolled version.

**Evidence.** Each lesson records command, `java -version`, JUnit version and the
real result. Never claim a run from reading code.

## 9. Pacing (optional, to be recalibrated)

The following estimates describe the original 85-lesson plan, not the expanded
99-lesson course. The 14 gap-closure lessons add further learning and practice;
recalibrate with learner feedback rather than presenting these as completion
promises. Per-lesson effort: F 1–1.5 h, C 1.5–2 h,
D 1.5–2.5 h, studio 3–4 h plus a 45-minute timed rerun a week later. Totals
(rounded): F 21 h, non-studio C 86 h, studios 56 h, D 12 h, mocks and gates 15 h.

| Path | Includes | Hours | Weeks at 8 h | Weeks at 12 h | Weeks at 20 h |
| --- | --- | ---: | ---: | ---: | ---: |
| Interview-ready from scratch | F and C, gates G1–G6 | ≈ 180 | 23 | 15 | 9 |
| Experienced Java developer | Pass G1 to test out F; C only; skim familiar lessons | ≈ 120 | 15 | 10 | 6 |
| Senior/principal depth | Everything including D, plus G7 | ≈ 190 | 24 | 16 | 10 |

Suggested weekly rhythm: three lesson sessions, one coding session, one timed
rerun or mock. Spaced repetition: rerun each studio cold 7 days later.

## 10. Rubric and readiness gates

### 10.1 Scoring rubric (0–4 per dimension)

| # | Dimension | 0 anchor | 2 anchor | 4 anchor |
| --- | --- | --- | --- | --- |
| 1 | Requirements and scope | Starts coding | States requirements but no non-goals | Bounded scope, non-goals, assumptions checked with interviewer |
| 2 | Domain model and invariants (critical) | Classes without rules | Invariants named, some unenforced | Every invariant has an enforcing owner and a test |
| 3 | API and contracts | Ad hoc methods | Reasonable methods, vague failures | Minimal API, stated preconditions, results and thread-safety |
| 4 | Code correctness and Java fluency (critical) | Does not compile or core path wrong | Core path works, edge cases missed | Core path correct, idiomatic, edge cases handled |
| 5 | Concurrency and failure (critical; "failure handling" if no shared state) | Ignores shared state | Locks present, reasoning incomplete | Names guard, visibility edge and failure atomicity; tests an interleaving |
| 6 | Testing | None | Happy-path tests | Invariant, state-matrix and concurrency tests chosen deliberately |
| 7 | Trade-offs and communication | Single option, no reasons | Options listed, no consequence | Options, constraints, consequences and reversal conditions; clear production boundary |

**Fatal faults** (score capped at 2 overall): core code that does not compile at
time; no invariants stated; shared mutable state with no acknowledgement of
concurrency; money in `double`.

**Pass.** Mean ≥ 3.0, no dimension < 2, critical dimensions ≥ 3.
**Senior bar.** Mean ≥ 3.3 and an unprompted production-boundary statement.

### 10.2 Time budgets for a mock

| Minute | 45-minute mock | 60-minute mock |
| --- | --- | --- |
| Clarify and scope | 0–5 | 0–6 |
| Model and invariants | 5–12 | 6–15 |
| API and states | 12–17 | 15–22 |
| Core code | 17–35 | 22–44 |
| Concurrency, failure, tests | 35–41 | 44–54 |
| Extensions and boundary | 41–45 | 54–60 |

### 10.3 Gates

| Gate | After | Task and conditions | Pass criteria (all required) |
| --- | --- | --- | --- |
| **G1** Java fluency | M03 | 30-minute build of an immutable value class, a sealed hierarchy with exhaustive `switch`, and a generic container, with own tests; then 12 written trap questions (mutated key, erasure, aliasing, PQ iteration, comparator/equals mismatch, etc.) | Builds green; ≥ 10 of 12 correct. Experienced developers use this to test out tier F |
| **G2** Model | M07 | Unseen prompt (not a studio), 30 minutes | Scope with ≥ 3 non-goals; ≥ 6 invariants each tied to an enforcer; state diagram; API ≤ 8 methods; ≥ 6 contract tests passing; rubric dimensions 1–3 each ≥ 3 |
| **G3** Concurrency | M09 | Six provided broken snippets (check-then-act, lost update, unsafe publication, missing `volatile` flag, lock-order deadlock, compound `ConcurrentHashMap` use); ≤ 10 minutes each | ≥ 5 of 6 diagnosed with defect class (data race or race condition), the JLS or API reason, and a fix; for 2, a deterministic test that fails before and passes after; happens-before edge named for each fix |
| **G4** Boundary | M11 | Eight scenarios (JVM crash mid-update, two app instances, retry after timeout, duplicate request, etc.) | ≥ 7 of 8 name the correct guarantor (Java lock, constraint or conditional update, idempotency key, none); one in-memory design amended to use a versioned write |
| **G5** Studios | M12–M13 | Four studios timed at 60 minutes: one from M12, one from 13.01–13.04, one from 13.05–13.08, plus one free choice | Mean ≥ 3.0, no dimension < 2; core tests green by minute 60 in ≥ 3 of 4 |
| **G6** Readiness | M14 | Three mocks of 45 minutes on **held-out** prompts, on three different days within three weeks, no prompt repeated | Pass criteria in 10.1 on ≥ 2 of 3 and mean ≥ 3.0 overall; no fatal fault |
| **G7** Senior/principal (optional) | G6 | Design review of a provided flawed design with 7 seeded defects, 15 minutes; plus one mock; plus a written evolution and production-boundary note | ≥ 5 of 7 defects found and ranked; mock mean ≥ 3.3; note names ≥ 3 non-obvious failure modes and an API-evolution plan |

**Held-out transfer prompts** (names only; never authored as lessons): ATM,
tic-tac-toe or connect-four, in-memory file system, text editor with undo,
in-process pub/sub, logging framework, limit order book, URL shortener class
design. Learners should not rehearse these before G6.

## 11. Lesson-production contract (for future authors)

Authors own only the files assigned in their prompt. They do not edit manifests,
UI, routes, tests, dependencies or other writers' files, do not commit, and do
not claim anything unexecuted.

1. **Read before writing.** Read the cited JLS section, API page or JEP. A
   landing page, abstract or table of contents is not a read. Cite what you
   read, its version (JDK 21 pages, JUnit 6.1.x docs) and the section.
2. **Original explanations.** No copied paragraphs, figures, exercises or
   solutions from books or tutorials. Books (for example Java Concurrency in
   Practice, Effective Java, the Gang of Four book, Designing Data-Intensive
   Applications) may be named as optional further reading, never reproduced.
   Distinguish documented behavior from the author's analysis.
3. **Frontmatter.** `title` (exact manifest title), `subtitle`, `description`,
   `readingTime`.
4. **Lesson skeleton.**
   - Opening: at most three sentences stating the problem. Minimal storytelling:
     one neutral scenario sentence at most; no named companies or personas.
   - Precise terms, as a table when there are three or more.
   - The mechanism, with the smallest runnable code.
   - A concrete failure trace: broken code, the interleaving or input that
     breaks it, and the observed symptom.
   - Edge cases and errors (nulls, empty inputs, overflow, interruption, clock
     skew, duplicates) relevant to the topic.
   - A decision or trade-off table.
   - The deliverable from this plan, plus one `details.knowledge-check` block.
   - A short takeaway. No hand-written "Next" links.
5. **Length.** F 900–1,400 words, C 1,200–2,000, D 1,500–2,500, studio
   2,500–4,000 plus code. Explanation governs length; remove repeated caveats.
6. **Executable examples.** Follow §8. Compile with `--release 21`, run on a real
   JDK 21 runtime, rerun concurrency tests at least 50 times, and record command,
   `java -version` and result. If something cannot run, say so; do not infer.
7. **Diagrams.** At least one original SVG per lesson under
   `/images/notebooks/java-lld/`, following §7.1, rendered and checked in
   Chromium with the existing Playwright installation.
8. **Citations.** Markdown footnotes. JMM and concurrency lessons cite the exact
   JLS rule or API sentence behind each claim. Prefer JLS, JDK API, JEP, JUnit and
   PostgreSQL documentation over blogs; use secondary sources only where §12
   marks them as such.
9. **Crosslinks.** Link only to routes that exist at authoring time, verified by
   the file and its manifest entry. Today that means the paths in §13. For
   lessons in this curriculum that are not yet written, link to the curriculum
   section anchor, not the future lesson route.
10. **Safety.** Examples are bounded and local; no network calls, no privileged
    commands, no secrets, no destructive operations.
11. **Review stages.** Draft → examples executed → technical review by someone
    other than the author (mandatory for all of M08, M09, M10 and M11, and for
    every studio) → figure render check → citation check → integration. The site
    must show unwritten lessons as unwritten.

## 12. Source register

HTTP status was checked on 2026-10-24 (all 200 unless noted). The JLS anchors
were also confirmed to exist with the expected section titles.

**Language and platform (primary)**

| Key | Resource | URL |
| --- | --- | --- |
| JLS-21 | Java Language Specification, SE 21 | https://docs.oracle.com/javase/specs/jls/se21/html/index.html |
| JLS-4 | Types, values, variables (4.5 parameterized, 4.8 raw, 4.10 subtyping) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html |
| JLS-5 | Conversions (5.1.7 boxing, 5.1.8 unboxing) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-5.html |
| JLS-8 | Classes (8.1.1.2 sealed, 8.3.1.4 volatile, 8.4.8 overriding, 8.9 enums, 8.10 records) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-8.html |
| JLS-9 | Interfaces (9.1.4 permitted subtypes) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-9.html |
| JLS-11 | Exceptions (11.1, 11.2) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-11.html |
| JLS-12 | Execution (12.5 creating instances) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-12.html |
| JLS-14 | Statements (14.11 switch, 14.20.3 try-with-resources, 14.30 patterns) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-14.html |
| JLS-15 | Expressions (15.21 equality operators) | https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html |
| JLS-17 | Threads and Locks: 17.1 synchronization, 17.2 wait sets, 17.4.1 shared variables, 17.4.4 synchronization order, 17.4.5 happens-before, 17.5 `final` field semantics, 17.6 word tearing, 17.7 `double`/`long` | https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html |
| JEP-444 | Virtual Threads (final in 21) | https://openjdk.org/jeps/444 |
| JEP-491 | Synchronize virtual threads without pinning (24) | https://openjdk.org/jeps/491 |
| JEP-395 / 409 | Records (16), sealed classes (17) | https://openjdk.org/jeps/395 · https://openjdk.org/jeps/409 |
| JEP-440 / 441 | Record patterns, pattern matching for switch (21) | https://openjdk.org/jeps/440 · https://openjdk.org/jeps/441 |
| JEP-431 | Sequenced collections (21) | https://openjdk.org/jeps/431 |
| JEP-453 / 505 / 525 | Structured concurrency, preview in 21 / 25 / 26 | https://openjdk.org/jeps/453 · https://openjdk.org/jeps/505 · https://openjdk.org/jeps/525 |
| JEP-446 / 506 | Scoped values, preview in 21, final in 25 | https://openjdk.org/jeps/446 · https://openjdk.org/jeps/506 |
| JEP-456 / 513 | Unnamed variables (final in 22), flexible constructor bodies (final in 25) | https://openjdk.org/jeps/456 · https://openjdk.org/jeps/513 |
| Roadmap | Oracle Java SE support roadmap (LTS list) | https://www.oracle.com/java/technologies/java-se-support-roadmap.html |
| JDK-21 | JDK 21 project page | https://openjdk.org/projects/jdk/21/ |

**JDK 21 API (primary)** under `https://docs.oracle.com/en/java/javase/21/docs/api/java.base/`

| Area | Pages |
| --- | --- |
| Core | `java/lang/Object.html`, `java/lang/Record.html`, `java/lang/Enum.html`, `java/lang/Comparable.html`, `java/lang/Throwable.html`, `java/lang/AutoCloseable.html`, `java/lang/Thread.html`, `java/lang/Thread.Builder.html`, `java/lang/invoke/VarHandle.html` |
| Collections | `java/util/Collection.html`, `List.html`, `Map.html`, `HashMap.html`, `TreeMap.html`, `LinkedHashMap.html`, `PriorityQueue.html`, `Comparator.html`, `SequencedCollection.html`, `Collections.html`, `Objects.html`, `Optional.html`, `EnumMap.html` (all under `java/util/`) |
| Concurrency | `java/util/concurrent/package-summary.html` (memory-consistency properties), `atomic/package-summary.html`, `atomic/AtomicReference.html`, `atomic/LongAdder.html`, `locks/package-summary.html`, `locks/ReentrantLock.html`, `locks/Condition.html`, `ConcurrentHashMap.html`, `BlockingQueue.html`, `Semaphore.html`, `CountDownLatch.html`, `ExecutorService.html`, `Executors.html`, `ScheduledThreadPoolExecutor.html`, `DelayQueue.html`, `CompletableFuture.html`, `CopyOnWriteArrayList.html`, `ConcurrentSkipListMap.html` |
| Time, money, random | `java/time/package-summary.html`, `Clock.html`, `Instant.html`, `ZonedDateTime.html`, `ZoneId.html`, `java/math/BigDecimal.html`, `java/util/Currency.html`, `java/util/random/RandomGenerator.html` |

**Learning and tooling (primary or official)**

| Key | Resource | URL |
| --- | --- | --- |
| Dev.java | Official Java learning site | https://dev.java/learn/ |
| Tutorials | Oracle tutorials: generics, collections, exceptions, concurrency, date-time | https://docs.oracle.com/javase/tutorial/java/generics/index.html · https://docs.oracle.com/javase/tutorial/collections/index.html · https://docs.oracle.com/javase/tutorial/essential/exceptions/index.html · https://docs.oracle.com/javase/tutorial/essential/concurrency/index.html · https://docs.oracle.com/javase/tutorial/datetime/index.html |
| VT-guide | Oracle virtual-threads guide | https://docs.oracle.com/en/java/javase/21/core/virtual-threads.html |
| JUnit | JUnit user guide (6.1.3 at check time) | https://docs.junit.org/current/user-guide/ |
| Maven | Getting started | https://maven.apache.org/guides/getting-started/ |
| jcstress | OpenJDK concurrency stress tool | https://github.com/openjdk/jcstress |
| JMH | OpenJDK microbenchmark harness | https://github.com/openjdk/jmh |
| jqwik | Property testing (JUnit 6 compatibility unverified) | https://jqwik.net/docs/current/user-guide.html |

**Memory model background (authoritative, secondary to the JLS)**

| Key | Resource | URL |
| --- | --- | --- |
| JSR-133 FAQ | Pugh, memory-model FAQ | https://www.cs.umd.edu/~pugh/java/memoryModel/jsr-133-faq.html |
| Cookbook | Lea, JSR-133 cookbook for compiler writers | http://gee.cs.oswego.edu/dl/jmm/cookbook.html |
| JMM-pragmatics | Shipilëv, "Java Memory Model Pragmatics" | https://shipilev.net/blog/2014/jmm-pragmatics/ |
| JCIP | Book site, link only | https://jcip.net/ |

The ACM Digital Library page for the JMM paper returned 403 to automated
checking and is not listed.

**Design, contracts and verification (authoritative)**

| Key | Resource | URL |
| --- | --- | --- |
| Parnas | On the criteria to be used in decomposing systems into modules | https://www.win.tue.nl/~wstomv/edu/2ip30/references/criteria_for_modularization.pdf |
| Liskov-Wing | A behavioral notion of subtyping | https://www.cs.cmu.edu/~wing/publications/LiskovWing94.pdf |
| Herlihy-Wing | Linearizability | https://cs.brown.edu/~mph/HerlihyW90/p463-herlihy.pdf |
| QuickCheck | Claessen and Hughes | https://www.cs.tufts.edu/~nr/cs257/archive/john-hughes/quick.pdf |
| Vernon | Effective Aggregate Design, parts 1–3 | https://www.dddcommunity.org/wp-content/uploads/files/pdf_articles/Vernon_2011_1.pdf (and `_2`, `_3`) |
| Fowler | Value Object, Anemic Domain Model, DDD Aggregate, Test Double, "Mocks Aren't Stubs", Dependency Injection, Money pattern | https://martinfowler.com/bliki/ValueObject.html · https://martinfowler.com/bliki/AnemicDomainModel.html · https://martinfowler.com/bliki/DDD_Aggregate.html · https://martinfowler.com/bliki/TestDouble.html · https://martinfowler.com/articles/mocksArentStubs.html · https://martinfowler.com/articles/injection.html · https://martinfowler.com/eaaCatalog/money.html |

**Persistence, case-specific and standards**

| Key | Resource | URL |
| --- | --- | --- |
| PG-iso | PostgreSQL transaction isolation | https://www.postgresql.org/docs/current/transaction-iso.html |
| PG-locks | PostgreSQL explicit locking | https://www.postgresql.org/docs/current/explicit-locking.html |
| PG-range | Range types and exclusion constraints | https://www.postgresql.org/docs/current/rangetypes.html |
| PG-constraints | Constraints | https://www.postgresql.org/docs/current/ddl-constraints.html |
| Stripe-idem | Idempotent requests | https://docs.stripe.com/api/idempotent_requests |
| IETF-idem | Idempotency-Key header (Internet-Draft, not a standard) | https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/ |
| IETF-rl | RateLimit headers (Internet-Draft, not a standard) | https://datatracker.ietf.org/doc/draft-ietf-httpapi-ratelimit-headers/ |
| RFC-9110 | HTTP semantics | https://www.rfc-editor.org/rfc/rfc9110.html |
| Stripe-rl | Stripe engineering on rate limiters (secondary, vendor engineering blog) | https://stripe.com/blog/rate-limiters |
| Timing wheels | Varghese and Lauck | https://www.cs.columbia.edu/~nahum/w6998/papers/sosp87-timing-wheels.pdf |
| crontab | POSIX crontab (scheduler background only) | https://pubs.opengroup.org/onlinepubs/9699919799/utilities/crontab.html |
| Caffeine | Production in-process cache design notes | https://github.com/ben-manes/caffeine/wiki |
| FIDE | Laws of Chess handbook (check the current version when authoring) | https://handbook.fide.com/chapter/E012023 |
| ISO 4217 | Currency codes, via the maintenance agency | https://www.currency-iso.org/ |
| IANA tz | Time zone database | https://www.iana.org/time-zones |

## 13. Verified crosslink targets

Verified on 2026-10-24 by the existence of the lesson file and its manifest or
learning-path entry. Re-verify at authoring time.

| Area | Verified paths |
| --- | --- |
| System design core (`/system/learn/…/`) | `requirements-and-invariants`, `keys-constraints-and-invariants`, `api-contracts-and-validation`, `errors-and-retry-contracts`, `idempotent-consumers`, `transaction-boundaries`, `isolation-and-anomalies`, `locks-and-deadlocks`, `connection-pools-and-database-limits`, `timeouts-and-unknown-outcomes`, `sagas-and-compensation`, `clocks-and-causality`, `workers-and-bounded-concurrency`, `scheduling-and-work-claims`, `retry-budgets-and-dead-letters`, `workflow-state-and-orchestration`, `cache-aside-and-write-patterns`, `stampedes-and-concurrent-fills`, `ttl-and-eviction`, `freshness-and-invalidation`, `rate-limits-and-load-shedding`, `design-a-rate-limiter`, `design-a-notification-system`, `design-a-payment-system`, `design-a-ticket-booking-system`, `monoliths-and-service-boundaries` |
| Operating systems (`/os/…/`) | `data-races-and-happens-before`, `atomics-memory-order-and-safe-publication`, `mutexes-spinlocks-and-futexes`, `condition-variables-and-bounded-queues`, `deadlocks-livelocks-and-starvation`, `semaphores-and-resource-limits`, `processes-threads-and-context-switches`, `cpu-caches-false-sharing-and-locality`, `signals-cancellation-and-shutdown`, `blocking-nonblocking-and-event-loops` |
| Networking (`/networking/…/`) | `backpressure-and-bounded-concurrency`, `timeouts-deadlines-and-retry-amplification`, `connection-limits-queues-and-time-wait` |
| Deployments (`/deployments/…/`) | `testing-boundaries-and-a-practical-test-portfolio`, `unit-integration-contract-and-end-to-end-tests` |
| Terms (`/terms/…/`) | `atomic-operation`, `deadlock`, `mutex`, `semaphore`, `condition-variable`, `thread`, `idempotency`, `consistency`, `cache`, `caching-strategies`, `ttl-and-eviction`, `backpressure`, `connection-pool` |

Crosslink use: M08 and M09 link OS and term pages as "what the OS and hardware
add"; M11 and each studio's S8 link the HLD lessons; M10.03 and M14 link the
testing-portfolio lesson. The existing system-design routes are the HLD side of
every hand-off; no HLD material is re-taught.

## 14. Gap closure for complete LLD coverage

The user confirmed the entry point and scope on 2026-10-25: loops/functions
already known, Java learned here, complete LLD, frameworks as optional bridges.
These additions close prerequisite and design-notation gaps rather than adding
a second backend course. `src/data/java-lld.ts` is the canonical title/order map.

| Module | Additional slug | Tier | Required mechanism and deliverable |
| --- | --- | --- | --- |
| M02 | `primitives-strings-boxing-and-overflow` | F | Primitive/reference distinctions, numeric promotion, overflow, null unboxing, string equality/immutability; failing-then-fixed boundary tests |
| M02 | `packages-access-static-and-nested-types` | F | Packages/imports, access boundaries, static versus instance lifetime, nested-type ownership; package diagram and compile-time boundary exercise |
| M02 | `lambdas-functional-interfaces-and-streams` | F | Functional interfaces, captured state, lazy one-use streams, pure transformations, explicit parallel caveats; loop/pipeline comparison and tests |
| M02 | `text-io-charsets-and-resource-ownership` | F | Explicit UTF-8, bounded input, resource lifetime and failure; local text round-trip tests without native object deserialization |
| M04 | `uml-class-diagrams-and-relationships` | C | Class/interface, association/dependency, inheritance/realization, cardinality and composition lifetime caveats; diagram mapped to actual Java |
| M04 | `sequence-state-and-package-diagrams` | C | Distinguish interaction order, lifecycle transitions, and package dependencies; three views of one design with whiteboard exercise |
| M05 | `adapter-and-facade-at-boundaries` | C | Interface translation versus a simpler subsystem entry point; tests and comparison with direct delegation |
| M05 | `bridge-and-independent-variation` | C | Two independent variation axes and composition instead of subclass cross-products; extension exercise |
| M05 | `composite-and-iterator-contracts` | C | Tree-shaped ownership and traversal; cycles, mutation and leaf-operation contracts |
| M05 | `proxy-and-controlled-access` | C | Same-interface access control, lazy/remote boundary caveats; distinguish decorator and adapter |
| M05 | `abstract-factory-and-prototype` | C | Compatible product families versus copying; distinguish Factory Method/static factory; shallow-copy failure |
| M05 | `template-method-and-inheritance-cost` | C | Fixed algorithm with overridable steps; constructor dispatch and fragile-hook failures; strategy alternative |
| M05 | `state-and-mediator` | C | Behavior by lifecycle state versus coordination between peers; transition invariants and central-mediator growth |
| M05 | `memento-flyweight-interpreter-and-pattern-coverage` | D | Snapshot/undo, shared intrinsic state, and small grammar evaluation; ownership, aliasing and complexity limits; complete 23-pattern coverage map |

Resources inspected for the accompanying Java track include the publisher's
Helsinki MOOC overview and parts 4/9, official dev.java language and collection
indexes, JLS 21, version-pinned JUnit 6.1.3 documentation, Maven's getting-started
guide, Caffeine's design notes, and selected Baeldung equality, SOLID, patterns
and executor articles. The resource cards identify specific uses and caveats.
The MOOC explicitly labels itself legacy/unmaintained; it is optional exercise
practice, not authority on Java 21. Baeldung is secondary reading, not a required
paid course or a substitute for platform contracts.

## 15. Integration, risks and operating decisions

**Integration:** the collection is registered through `src/data/notebooks.ts`
and the existing notebook reader at `/java-lld/`. Progress, notes, highlights,
navigation and graph generation reuse the existing mechanisms. Lesson tiers and
the learner guide explain entry points and ordering. Example sources live in
`public/examples/java-lld/`; the repository test command redirects generated
classes outside `public/`. A reproducible source-only ZIP supplies the public
download, and CI checks it against the current source.

**Optional new term refreshers** (≤ 6, none authored): happens-before, monitor,
aggregate, invariant, optimistic concurrency, state machine.

**Open decisions and risks**

| Item | Risk | Resolution before authoring |
| --- | --- | --- |
| JDK 21 runtime | `--release 21` alone does not pin the runtime | Separate JDK 21 installed; POM runtime gate and Java 21 CI; record actual evidence |
| jqwik with JUnit 6 | Unverified compatibility | Spike; otherwise stay with hand-rolled properties |
| Example project location | `public/examples/` is served statically | Repository test command uses `.java-lld-build/`; no generated `target/` may enter Astro assets; archive includes only README, POM and Java sources |
| Concurrency demos are nondeterministic | Flaky evidence | Prefer forced-interleaving tests; document probabilistic ones |
| Scope drift | Studios grow into HLD | Enforce §6.1 time and API-size limits and S8 hand-off |
| Gate validity | Self-scoring bias | Recommend a second scorer; treat gates as evidence, not certification |
| Debt-minimization claim in 13.04 | Optimality claims are easy to get wrong | Make no claim of minimal transfers unless proven and cited |
