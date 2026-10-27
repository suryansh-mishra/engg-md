---
title: "Case: an elevator controller"
subtitle: "A bounded, deterministic tick simulation with one owner thread: safety rules you can assert on every step, and a progress bound you can state and test."
description: "Build an elevator bank controller in Java 21 as a tick-driven simulation: one thread owns all car state, a bounded inbox accepts requests, doors-open implies stopped, a LOOK-style sweep and a worst-case wait bound, with tests for determinism, safety, queue limits and failure."
readingTime: "29 min"
---

An elevator controller is the case where the interesting design decision is not a class but a *thread*: which one is allowed to change the state of a car. This studio answers it by giving the state to a single owner thread, accepting requests from everyone else through a bounded queue, and advancing the world in discrete ticks so that every run can be replayed and every safety rule can be asserted after each step.

It is also the case where honesty about scope matters most. The code simulates *decisions*, not hardware. There are no motors, sensors, speeds or door obstructions. The package `lld.cases.elevator` is independent of the other studios, and the concurrency vocabulary comes from [blocking queues, semaphores and backpressure](/java-lld/blocking-queues-semaphores-and-backpressure/) and [threads, lifecycle and the execution model](/java-lld/threads-lifecycle-and-the-execution-model/). The state-machine background is in [state machines and legal transitions](/java-lld/state-machines-and-legal-transitions/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-elevator-controller.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-elevator-controller.svg" width="960" height="540" loading="lazy" alt="Car modes IDLE, MOVING and DOORS_OPEN with transitions, the order of work inside one tick, a traced run as a table, the sweep order for four requests (floors 2, 3, 5, then 4), and a panel listing what this model is not." /></a>
  <figcaption>Figure 1. Three car modes and one tick order. Everything the tests assert is a property of this loop: drain, dispatch, step every car once, publish.</figcaption>
</figure>

## S0. Clarify and scope

**Requirements (six).**

1. One bank of 1 to 8 cars serving 2 to 100 floors.
2. Two kinds of request: a *hall call* (a button on a landing, with a direction) and a *cabin call* (a floor chosen inside a specific car).
3. Requests arrive from any number of threads; the controller accepts or rejects each one immediately and never blocks the caller.
4. Time advances in ticks. Each tick, every car does at most one thing: move one floor, or count down its door timer.
5. Safety: a car with its doors open does not move.
6. Progress: every accepted request is eventually served, within a bound that can be computed from the configuration.

**Non-goals.** Real hardware and its timing; multiple banks or zones; optimal scheduling (no proof that the dispatcher minimizes anything); passenger counts or weight; emergency modes. Each would add inputs the model does not have, and the "What this model is not" panel of Figure 1 says the same thing.

**Assumptions.** Floors are numbered from 0. A tick is an abstract unit, and the controller does not know how long it lasts in seconds. Ticks are driven by the caller; `ControllerLoop` shows how a real thread would drive them.

## S1. Model

| Concept | Kind | Owner | Notes |
| --- | --- | --- | --- |
| `Request` | sealed interface | none | `HallCall(floor, direction)` and `CabinCall(car, floor)` records. |
| `Direction`, `CarMode` | enums | none | `UP`/`DOWN`; `IDLE`/`MOVING`/`DOORS_OPEN`. |
| `ElevatorConfig` | value (record) | injected | Floors, cars, inbox capacity, door ticks; each bounded in its constructor. |
| `Dispatcher` | strategy port | injected | Chooses a car for a hall call from read-only `CarView`s. |
| `Car` | state machine | the owner thread | Floor, mode, heading, door timer, a sorted map of stops. |
| `ElevatorController` | orchestrator | itself | Bounded inbox, the tick loop, published `Snapshot`. |
| `Snapshot`, `TickReport` | immutable values | none | What other threads and the caller may see. |
| `Simulation`, `ControllerLoop` | drivers | caller | A bounded loop on the calling thread; a thread that blocks while idle. |

A stop is recorded in the car as a floor with a *tag*: `UP`, `DOWN` or `ANY`. A hall call going up is tagged `UP`; a cabin call is tagged `ANY`, because a passenger inside wants to get out whichever way the car is heading. The tags are what let a car skip an opposite-direction hall call on the way past, which is the whole point of a sweep.

## S2. API and contract

| Method | Thread | Behaviour |
| --- | --- | --- |
| `submit(request)` | any | Validates, then offers to the bounded inbox. `Accepted(id)` or `Rejected(reason)`. Never blocks. |
| `tick()` | owner only | One step of the world; returns a `TickReport`. |
| `busy()` | owner only | True while anything is queued, moving, open or pending. |
| `awaitWork()` | owner only | Blocks until a request arrives if idle; interruptible. |
| `snapshot()` | any | The last published immutable `Snapshot`. |
| `accepted()` | any | Count of accepted requests. |
| `pending()` | owner only | Accepted but not yet served. |

`worstCaseTicks(config)` is a static function, and `Simulation.runUntilQuiet(controller, maxTicks)` is a bounded driver. That is seven instance methods, plus the static `worstCaseTicks` and the driver `Simulation.runUntilQuiet`; the tick-thread rule is the contract's most important sentence.

**Thread-safety statement.** `submit`, `snapshot` and `accepted` are safe from any thread. `tick`, `busy`, `pending` and `awaitWork` belong to *one owner thread*, claimed by whichever thread calls one of them first; a second thread calling one gets `IllegalStateException`. All car state is confined to the owner thread and reaches other threads only as an immutable `Snapshot` stored in an `AtomicReference`.

The publication is correct for a specific reason. `AtomicReference.set` and `get` have the memory effects of volatile writes and reads,[^atomicref] and a write to a volatile variable synchronizes-with all subsequent reads of it.[^jls17] A reader that sees a snapshot therefore sees everything the tick thread wrote into it before the `set`. Because `Snapshot` is built from records and copied lists, nobody can mutate it afterwards.

The claim rule has a limit worth stating: the first caller becomes the owner *permanently*, even if that thread has ended. A real deployment would add an explicit hand-off. The test suite only needs the rule that a second thread is refused.

## S3. State and invariants

| # | Invariant | Enforced by |
| --- | --- | --- |
| E1 | A car with doors open does not move | `step` changes floor only from IDLE or MOVING; the DOORS_OPEN to IDLE transition consumes a tick, so doors are seen closed before any movement |
| E2 | No accepted request is lost: accepted = served + pending | requests are removed from the inbox only into `carried`, which is removed only after dispatch; a stop is removed only when served |
| E3 | A car never reverses while a stop lies ahead in its heading | `stopsBeyond(heading)` is checked before any reversal |
| E4 | A car's floor stays in range and changes by at most one per tick | movement is toward an existing stop, and stops are validated at `submit` |
| E5 | Only the owner thread touches a car | `claimOwner()` on every owner-only method |
| E6 | The inbox is bounded | `ArrayBlockingQueue` with the configured capacity; `offer` fails when full |
| E7 | Every run with the same inputs gives the same outputs | no clock, no random, no thread in the tick path; the dispatcher breaks ties by lowest car number |

E1 and E4 are executable: the test helper `assertSafeStep` takes the snapshot before and after each tick and asserts them for every car. A bounded `ArrayBlockingQueue` is a FIFO queue with a fixed capacity,[^abq] which is exactly what E6 needs and why the code does not use an unbounded `LinkedBlockingQueue`.

The car modes form a small state machine:

| From | Event during a tick | To |
| --- | --- | --- |
| IDLE or MOVING | the car is at a floor that should be served | DOORS_OPEN (timer set to `doorTicks`) |
| IDLE or MOVING | there are stops elsewhere | MOVING (one floor) |
| IDLE or MOVING | there are no stops | IDLE |
| DOORS_OPEN | timer still above zero after decrement | DOORS_OPEN |
| DOORS_OPEN | timer reaches zero | IDLE (no movement this tick) |

## S4. Core mechanism

### One tick

```java
    public TickReport tick() {
        claimOwner();
        tick++;
        inbox.drainTo(carried, config.inboxCapacity());
        List<TickReport.Served> events = new ArrayList<>();
        while (!carried.isEmpty()) {
            dispatch(carried.peekFirst(), events);
            carried.removeFirst();
        }
        for (Car car : cars) {
            car.step(tick, events);
        }
        served += events.size();
        published.set(buildSnapshot());
        events.forEach(listener);
        return new TickReport(tick, events);
    }
```

The order is the design. First the inbox is drained into a private queue, so a request submitted a microsecond later waits for the next tick instead of being half-seen by this one. Then each request is dispatched to a car (a cabin call goes to its own car; a hall call goes to whatever the `Dispatcher` picks). Then every car steps once, in index order. Then the new state is published, and only after publication are the listeners told about served requests, so a listener that calls `snapshot()` sees a state consistent with the event.

Notice `peekFirst` then `removeFirst`. A request leaves `carried` only after `dispatch` returned, so a dispatcher that throws leaves it queued for the next tick, which S5 traces.

### One car step

```java
    void step(long tick, List<TickReport.Served> out) {
        if (mode == CarMode.DOORS_OPEN) {
            doorTicksLeft--;
            if (doorTicksLeft == 0) {
                mode = CarMode.IDLE;
            }
            return;
        }
        if (shouldStopHere()) {
            openDoors(tick, out);
            return;
        }
        if (stops.isEmpty()) {
            mode = CarMode.IDLE;
            return;
        }
        if (!stopsBeyond(heading)) {
            heading = heading.opposite();
        }
        floor += heading.delta();
        mode = CarMode.MOVING;
        if (shouldStopHere()) {
            openDoors(tick, out);
        }
    }
```

The first branch is the safety argument for E1. While the doors are open the method only counts down and returns; the line that changes `floor` is unreachable in that mode. When the timer hits zero the mode becomes IDLE and the method *returns*, so movement starts on the next tick at the earliest. With two door ticks the doors open on tick t, count 2 then 1, go IDLE at t+2, and the car moves at t+3; the tick numbers in the sweep test below (floor 2 served on tick 2, floor 3 on tick 5) show exactly that gap.

The decision of whether to stop is separate:

```java
    private boolean shouldStopHere() {
        EnumMap<Tag, List<Long>> here = stops.get(floor);
        if (here == null) {
            return false;
        }
        return here.containsKey(Tag.ANY) || here.containsKey(Tag.of(heading)) || !stopsBeyond(heading);
    }
```

The car stops for a cabin call, or a hall call that matches its heading, or when nothing lies beyond (a turning point serves every tag at that floor). This is the LOOK variation of the classic sweep: go in one direction as far as the last request, then reverse.[^elev] The source for the name is the disk-scheduling literature, where the same policy is described as "the elevator algorithm"; it is a secondary reference for the sweep idea, not a specification of any real elevator controller.

**A traced run.** With four requests, cabin 5, cabin 2, hall 4 down and hall 3 up, on a ten-floor single-car bank starting at floor 0 (door timer 2), the test asserts the served order as `id@floor tTick`:

```java
        assertEquals(List.of("2@2t2", "4@3t5", "1@5t9", "3@4t12"), order);
```

Read it as: request 2 (cabin 2) at floor 2 on tick 2; request 4 (hall 3 up) at floor 3 on tick 5; request 1 (cabin 5) at floor 5 on tick 9; request 3 (hall 4 down) at floor 4 on tick 12. The floors are served in the order 2, 3, 5, 4. The car goes up serving everything that matches or is a cabin call, passes floor 4 because that hall call points down, turns at 5, and comes back to serve 4. That is not shortest-path service; it is a rule that lets every request be served in bounded time.

### Dispatch

`NearestCarDispatcher` scores each car by distance, plus two per pending stop, plus four if the car is moving away from the call, and takes the lowest; ties go to the lowest car number so the choice is deterministic. The scoring weights are tuning knobs, and a test pins the cost function on constructed positions so a change is visible. The assignment is *sticky*: once a request belongs to a car it stays there until served. That keeps the progress argument simple, and it is the price of not re-optimizing.

## S5. Concurrency and failure

### Who owns what

| State | Owner | How others see it |
| --- | --- | --- |
| inbox | shared; `ArrayBlockingQueue` | `submit` offers, the tick thread drains |
| `carried`, `cars`, tick count | the tick thread only | not visible |
| published `Snapshot` | written by the tick thread | `AtomicReference` read |
| `accepted`, `nextId` | atomics | any thread |

The tick path has no lock. That is not a clever trick; it follows from confining the mutable state to one thread so that only the inbox and a few counters are shared. The lessons on [race conditions](/java-lld/race-conditions-check-then-act-and-read-modify-write/) describe the bugs this avoids.

### Submitting under load

```java
        long id = nextId.incrementAndGet();
        accepted.incrementAndGet();
        if (!inbox.offer(new Pending(id, request))) {
            accepted.decrementAndGet();
            return new SubmitResult.Rejected(SubmitResult.Reason.QUEUE_FULL);
        }
        return new SubmitResult.Accepted(id);
```

`offer` returns immediately with `false` when the queue is full, so a caller is told *now* that the system is saturated; it is never blocked and nothing is silently dropped. The rejected request is never served, which a test asserts by submitting to floor 7 with a full inbox and checking that floor 7 never appears. Ids are unique and increasing, but not dense: a rejected submit consumed one. The `accepted` counter is incremented before the offer and undone on failure, so for a brief moment it can overcount; the documented identity "at rest, accepted equals served plus pending" is what the tests check, and only at rest.

A forced test has ten threads released by a `CyclicBarrier` race for an inbox of capacity three: exactly three are accepted and exactly seven get `QUEUE_FULL`, and then the three are all served.[^barrier]

### The thread that drives ticks

```java
    private static void run(ElevatorController controller) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                controller.awaitWork();
                controller.tick();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
```

`awaitWork` blocks in `inbox.take()` when nothing is pending, so an idle building costs no CPU. An interrupt is the stop signal, and the interrupt flag is restored so the owner of the thread can see it; the exception is not swallowed. `ControllerLoop` does not pace ticks; it ticks back to back while work remains, and a deployment would add a delay between ticks from a clock. That is a deliberate omission, stated in the class documentation, not an oversight. A test starts four producer threads, 200 requests in total, and checks that all are served and that every listener call ran on the single thread named `elevator-tick`.

### Failure: the dispatcher throws

| Step | Event | State afterwards |
| --- | --- | --- |
| 1 | `submit(HallCall(3, UP))` | accepted, in the inbox; `pending()` is 1 |
| 2 | `tick()`: the inbox is drained to `carried`, `dispatch` calls a dispatcher that throws on its first call | the exception propagates; the request is still in `carried`; no car has stepped; the published snapshot is unchanged |
| 3 | `pending()` | still 1: nothing is lost |
| 4 | the next ticks use a dispatcher that works | the request is assigned and served; `pending()` is 0; `served` is 1 |

Step 2 has one honest wrinkle: the tick counter was already incremented before the exception, so the internal counter and the published snapshot's tick can differ by one until the next successful tick. The tests assert the part that matters (no request lost, and it is served later); they do not hide the wrinkle. A dispatcher that returns a car number that does not exist is treated the same way and rejected with `IllegalStateException`.

### Progress and fairness

A request is dispatched on the tick after it is submitted and then belongs to one car. The car sweeps in one direction until nothing lies ahead, then reverses, so the farthest a request can wait is two full sweeps plus the door dwell at each stop it makes on the way. The code states the bound as a function:

```java
    public static long worstCaseTicks(ElevatorConfig config) {
        long moves = 2L * (config.floors() - 1);
        long dwell = (2L * config.floors() + 1) * config.doorTicks();
        return 1 + moves + dwell;
    }
```

For 12 floors and 2 door ticks it is 1 + 22 + 50 = 73 ticks. The argument: in two sweeps the car visits each floor at most twice and pays one dwell per visit, new requests that arrive behind it do not delay it, and new requests ahead of it add at most one dwell per floor, because a floor is served at most once per pass. A same-floor request while the doors are open is served at once and does *not* extend the dwell, which is what stops passengers from holding the doors open forever; a test presses the current floor on every tick for 30 ticks and the doors still close after three.

The test `everyAcceptedRequestIsServedWithinTheWorstCaseBoundAndNoCarEverBreaksSafety` runs 40 seeded random scenarios of 400 ticks of arrivals plus drain, asserts that every wait is at most the bound, that accepted equals served, and that `assertSafeStep` holds after every tick. The committed test asserts the bound and nothing tighter, so the lesson quotes no observed worst case. This is an argument plus a bounded random check, not a proof or an exhaustive search. The honest wording is "no request starved in these runs, and here is why it should not".

The fairness claim is also limited. The bound says *eventually, within a computed time*. It does not say the dispatcher is optimal, that cars are evenly loaded, or that a car with a long list is helped by an idle one: assignments are sticky.

## S6. Tests

| Class | Tests | Covers |
| --- | --- | --- |
| `ElevatorControllerTest` | 15 | exact trace of one cabin call, hall call at the idle car's floor, sweep order with skipped opposite calls, same-floor request with doors open, door-hold fairness, bad requests, full inbox, dispatcher cost function, determinism, the worst-case bound with per-tick safety, owner thread rule, dispatcher failure, bad dispatcher result, bounded simulation, configuration |
| `ElevatorConcurrencyTest` | 3 | ten threads against three inbox slots, four producers against the loop thread, an idle loop that blocks and stops on interrupt |

The trace test is the clearest documentation of the timing. For a cabin call to floor 3 on a ten-floor bank, the lines are `tick:floor:mode:doorTicksLeft:served`:

```java
                List.of(
                        "1:1:MOVING:0:0",
                        "2:2:MOVING:0:0",
                        "3:3:DOORS_OPEN:2:1",
                        "4:3:DOORS_OPEN:1:0",
                        "5:3:IDLE:0:0",
                        "6:3:IDLE:0:0",
                        "7:3:IDLE:0:0"),
```

The determinism test runs the same seeded 150-tick script twice and compares the entire log (served events and car snapshots) for equality, and checks that a different seed gives a different log, so the comparison is not vacuous. There is no `Thread.sleep` in any test; time is the tick count.

**Evidence from the run that produced this lesson.** JDK 21.0.13, JUnit 6.1.3, from `public/examples/java-lld`:

```bash
mvn -Dtest='lld.cases.elevator.*Test' test
```

Result: 165 test executions from 18 methods (the three concurrency methods run 50 times each), 0 failures, 0 errors, 0 skipped, well under a second per class. No repetition failed, which shows no flake in 50 tries per test and is not a proof.

## S7. Extensions and what they break

1. **Destination dispatch** (the passenger enters the destination at the landing). A request now has an origin and a destination; the car must pick up before dropping off, so E2 needs a "picked up" state per request and the progress bound needs a new argument, because the stop set is no longer independent of the order.
2. **Priority or an out-of-service car.** Taking a car out of service must reassign its pending stops, which breaks the stickiness the bound relies on. The re-dispatch has to keep E2 (nothing is lost) and restate the bound for the remaining cars.

## S8. Production boundary

Everything above is a decision layer. A production controller adds a hardware abstraction (drive, door and load sensors with real timing and faults), an independent safety circuit that does not depend on this code, persistence of calls across restarts, and monitoring. A tick would be driven by a monotonic clock, which is the subject of [clocks as dependencies and monotonic time](/java-lld/clocks-as-dependencies-and-monotonic-time/). Request ingestion at scale looks like the system-design patterns for [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/) and [scheduling and work claims](/system/learn/scheduling-and-work-claims/). The simulation's `QUEUE_FULL` is a small example of backpressure, discussed in [blocking queues, semaphores and backpressure](/java-lld/blocking-queues-semaphores-and-backpressure/).

## Trade-off prompts

Decide your own answer first; the hidden answers are in the check block below.

1. **Central dispatcher or per-car decisions.** What does each cost, and what does the code's choice make easy?
2. **How can a far request starve?** Describe a policy under which it can, and the property of this design that prevents it.
3. **Tick-driven or event-driven.** What do you gain from ticks, and what do you lose?
4. **A full inbox.** Compare rejecting, blocking the caller and dropping the oldest request.

| Decision | Chosen here | Alternative | What the alternative costs |
| --- | --- | --- | --- |
| Dispatch | One central dispatcher, sticky assignment | Cars bid for each call | Distributed decisions, harder determinism |
| Scheduling | LOOK sweep | Nearest-request-first | Better average, but a far request can starve |
| Time | Discrete ticks | Event-driven with timers | Realistic timing, but non-deterministic tests |
| Overload | Reject with `QUEUE_FULL` | Block, or drop oldest | Hidden latency, or lost requests |
| Threading | One owner thread, no lock | A lock on every car | Simpler to reason about the wait; contention and lock order |

## Exercise: rerun it from a blank file in 45 minutes

Start with an empty package and no copy of this code. Time-box: 45 minutes. You are done when your tests satisfy every criterion.

**Acceptance criteria.**

1. Six requirements and at least three non-goals, one stating that no hardware is simulated.
2. Hall and cabin calls as a sealed type; bounded configuration validated in a constructor.
3. A bounded `submit` that never blocks and a test showing `QUEUE_FULL` rejects, with the rejected request never served.
4. A single owner thread for all car state, with a test that a second thread calling `tick` is refused.
5. A test with an exact tick-by-tick trace of one request, including the door timer, and a sweep test where one opposite-direction call is served last.
6. A per-tick safety check run in a randomized test: doors open implies the car did not move, and it does not teleport.
7. A determinism test comparing two runs with the same seed, and a worst-case bound function with a test that every wait stays below it.
8. A note explaining what your simulation does *not* model.

<details class="knowledge-check">
<summary>Answers to the four trade-off prompts, and a self-check for the rerun</summary>

**1. Central dispatcher or per-car decisions.** A central dispatcher sees every car and every call, so assignment is deterministic and easy to test and to bound; its cost is that it is a single point of decision and, at scale, a bottleneck. Per-car decisions (cars bid or each follows a local rule) scale and degrade gracefully but make behaviour emergent, ties and duplicate service possible, and the progress bound harder to prove. The code chooses central and sticky, so the bound is one paragraph. Choose bidding when the cars are separate machines with their own failure modes.

**2. How a far request starves.** Under nearest-request-first (shortest seek), new requests close to the car keep being served before an old far one, so the far request can wait without limit; the reference for the sweep algorithm names this risk for shortest-seek policies. Here the car's behaviour is a sweep: it keeps its heading until nothing lies ahead, so it must reach the farthest assigned stop in one direction before reversing, and the request waits at most two sweeps plus dwell. The property that prevents starvation is the monotone sweep, plus the rule that same-floor presses do not extend the dwell.

**3. Tick-driven or event-driven.** Ticks give a deterministic replay: the same inputs always yield the same outputs, every safety rule can be asserted after every step, and tests need no sleeps. The cost is that time is quantized and abstract; a real car's timing, sensor events and faults arrive asynchronously, and a tick length has to be chosen. Event-driven code is closer to the hardware but needs timers, ordering rules for simultaneous events and much harder tests. A common design keeps a tick core like this one and feeds it from a real clock.

**4. A full inbox.** Rejecting gives the caller an immediate, explicit answer and a bounded system, at the price of the caller needing a retry or a message to the passenger. Blocking the caller hides saturation as latency and can stall the thread that handles buttons. Dropping the oldest request silently breaks the rule that an accepted request is owed service, so it is only acceptable if the request was never accepted, which makes it a rejection in disguise. The code rejects.

**Self-check for the rerun.** Your solution should satisfy these: only one thread can call `tick`; the state seen by other threads is an immutable snapshot published after the step; a request leaves its queue only after it has been handed on; the door-open to idle transition consumes a tick; the dispatcher breaks ties deterministically; the bound function has a test; and your notes say that the model has no hardware, physics or optimality claim.

</details>

**Takeaway:** make one thread the owner of the mutable state, put a bounded queue in front of it, and advance in ticks. Then safety is an assertion you can run after every step and progress is a bound you can compute and test. The model decides; it does not move metal.

Source: [`ElevatorController.java`](/examples/java-lld/src/main/java/lld/cases/elevator/ElevatorController.java), [`Car.java`](/examples/java-lld/src/main/java/lld/cases/elevator/Car.java), [`NearestCarDispatcher.java`](/examples/java-lld/src/main/java/lld/cases/elevator/NearestCarDispatcher.java), [`ControllerLoop.java`](/examples/java-lld/src/main/java/lld/cases/elevator/ControllerLoop.java), [`ElevatorControllerTest.java`](/examples/java-lld/src/test/java/lld/cases/elevator/ElevatorControllerTest.java), [`ElevatorConcurrencyTest.java`](/examples/java-lld/src/test/java/lld/cases/elevator/ElevatorConcurrencyTest.java). Run `mvn -Dtest='lld.cases.elevator.*Test' test` from `public/examples/java-lld`. Next: [chess and board games](/java-lld/case-chess-and-board-games/), where the central rule is that a move may not leave your own king in check.

## References

[^jls17]: Oracle, [The Java Language Specification, Java SE 21, chapter 17](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html), section 17.4.4: a write to a volatile variable synchronizes-with all subsequent reads of that variable.
[^atomicref]: Oracle, [`java.util.concurrent.atomic.AtomicReference`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/atomic/AtomicReference.html): `get` and `set` have the memory effects of `VarHandle.getVolatile` and `setVolatile`.
[^abq]: Oracle, [`java.util.concurrent.ArrayBlockingQueue`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/ArrayBlockingQueue.html): a bounded blocking queue backed by an array, ordered FIFO.
[^barrier]: Oracle, [`java.util.concurrent.CyclicBarrier`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CyclicBarrier.html): a synchronization aid in which a fixed number of threads wait for each other at a barrier point.
[^elev]: Wikipedia, [Elevator algorithm](https://en.wikipedia.org/wiki/Elevator_algorithm) (secondary source; disk scheduling): the LOOK variation goes only as far as the final request in a direction and then reverses; shortest-seek-first policies can starve requests.
