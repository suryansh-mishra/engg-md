---
title: "Clocks as dependencies and monotonic time"
subtitle: "Inject a Clock for 'what time is it', a separate Ticker for 'how long has it been', and never use one to answer the other's question."
description: "Separate calendar questions from elapsed-time questions: an injected java.time.Clock for expiry dates, a Ticker over System.nanoTime for timeouts, deterministic tests with no sleeping, a wall-clock step-back failure, and a counter-wraparound case that breaks the obvious comparison."
readingTime: "14 min"
---

Code that calls `Instant.now()` or `System.currentTimeMillis()` directly cannot be tested without waiting, and tests that wait are slow, flaky or both. The usual fix is to pass the clock in. That fix is necessary but incomplete, because programs ask two different questions about time. One is "what is the date and time now?", used for expiry dates, billing periods and audit stamps. The other is "how much time has passed since I started?", used for timeouts, rate limits and latency measurements. They look alike and are answered by different sources with different failure modes. This lesson gives each question its own abstraction, tests both without sleeping, and demonstrates exactly how mixing them goes wrong.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/clocks-as-dependencies-and-monotonic-time.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/clocks-as-dependencies-and-monotonic-time.svg" width="960" height="540" loading="lazy" alt="Two parallel lanes. The top lane, calendar questions, shows an injected Clock feeding ExpiringToken, where the wall time can be set backwards. The bottom lane, elapsed questions, shows an injected Ticker feeding ElapsedTimeout, which compares a difference. A third strip shows the broken variants: a wall-clock timeout that never fires after a one hour step back, and an absolute comparison that overflows near the maximum counter value." /></a>
  <figcaption>Figure 1. Two questions, two injected sources. Mixing them produces the two failures at the bottom: a timeout that never fires and one that fires at once.</figcaption>
</figure>

## Question one: what time is it?

`java.time.Clock` is the standard seam for the current instant. Its documentation says the primary purpose of the abstraction is to let alternate clocks be plugged in, that applications should obtain the time from an object rather than a static method, which simplifies testing, and that best practice is to pass a `Clock` into any method that needs the current instant and zone; it names `fixed` and `offset` clocks as test options.[^clock] It also states a point that is easy to miss: the abstract class does not guarantee the result represents the actual current instant, because it lets the application supply a controlled view of it.[^clock] An injected clock is therefore a statement about *whose* time you are reading, and in a test the answer is "mine".

`ExpiringToken` shows the use. It is valid until an absolute point on the calendar, so "is it expired?" is a calendar question and belongs to the wall clock:

```java
public boolean isExpired() {
    return !clock.instant().isBefore(notAfter);
}
```

The test uses a `SettableClock`, a small subclass written for this lesson, because `Clock.fixed` cannot move. The `Clock` documentation requires every implementation to be thread-safe, so the test clock stores its instant in an `AtomicReference`.[^clock] The assertion walks the boundary with no sleeping: one nanosecond below `notAfter` the token is valid, and at equality it is expired, so the validity interval is half-open and the assertion message says so. A test that sleeps for a minute would be both slower and less precise.

A second property of the design is deliberate. If the wall clock is corrected backwards, a token that was expired becomes valid again. For a calendar deadline that is the correct reading: the rule is about the date, and the date changed. Whether that is acceptable is a policy decision, and the class Javadoc states it rather than leaving it to surprise someone.

`Clock` also carries a zone. `withZone` returns a view with a different zone that shares the same instant source; `clockViewsShareTheSameInstantButNotTheZone` advances the base clock and checks the Tokyo view sees the same instant with a different zone. Use `LocalDate.now(clock)` and friends so that the zone comes from the same injected object. The documentation warns that the no-argument `systemDefaultZone` hard-codes a dependency on the default zone, which is exactly what injection avoids.[^clock]

## Question two: how long has it been?

For elapsed time the JDK provides `System.nanoTime`, and its contract is narrower than most people remember. The documentation says it can only be used to measure elapsed time and is not related to any other notion of system or wall-clock time; the value is nanoseconds since some fixed but arbitrary origin (possibly in the future, so values may be negative), the same origin is used throughout one JVM instance, and the values become meaningful only when the difference between two of them from the same JVM instance is computed.[^nanotime] Two lessons follow. A raw `nanoTime` value must never be logged as a time, stored, or sent to another process. And the *difference* is the only meaningful quantity, so the code should hold start and compare differences.

The JDK has no interface for this. Wrapping `System.nanoTime` behind a small seam is something this lesson adds: `Ticker` is our own abstraction with one method, `long nanos()`, and a `system()` factory returning `System::nanoTime`. The word "monotonic" in the lesson title describes the property we want from the source within one JVM run; the `nanoTime` documentation does not use that word, so the test `systemTickerNeverGoesBackwardsWithinOneJvmRun` samples the real ticker a thousand times and checks that differences are non-negative. That is an observation on this machine, not a proof, which is why the contract we rely on is the documented one: arbitrary origin, differences only.

```java
public boolean hasElapsed() {
    return ticker.nanos() - startNanos >= timeoutNanos;
}
```

`ElapsedTimeout` captures the start from the ticker in its constructor and compares the difference to the timeout in nanoseconds. A `ManualTicker` backed by an `AtomicLong` supplies deterministic time in tests: `advance(Duration)` moves it, and nothing else does.

## Failure one: measuring elapsed time with the wall clock

`demo/WallClockTimeout` is broken on purpose. It stores `clock.instant()` at the start and later computes `Duration.between(started, clock.instant())`. The test `anElapsedTimeoutIsUnaffectedByAWallClockStepBackwards` advances both sources by 40 simulated seconds and then steps the *wall* clock back one hour, simulating a correction. `ElapsedTimeout` correctly reports that 40 seconds have elapsed against its 30-second timeout. The wall-clock version reports a negative measured duration and does not fire; in a real service it would not fire for about an hour. The companion test steps the wall clock *forward* a day with no real time passing: the broken timeout fires immediately, the ticker-based one does not.

The test cannot show how often real wall clocks move; a settable clock simulates that. What it does show is that the wall clock is the wrong source for this question whether or not corrections happen often, because nothing in the `Clock` documentation promises that successive readings never decrease. Ask the question the documentation says each API can answer.

## Failure two: comparing absolute counter values

The `nanoTime` documentation spells out the second pitfall: to compare elapsed time against a timeout, use `System.nanoTime() - startTime >= timeoutNanos` rather than `System.nanoTime() >= startTime + timeoutNanos`, because of the possibility of numerical overflow.[^nanotime] `demo/OverflowingDeadline` implements the second form on purpose. The test starts a `ManualTicker` at `Long.MAX_VALUE - 10_000_000_000` (ten seconds before the counter wraps) and creates both versions with a 20-second timeout. The broken one computes a deadline that overflows to a huge negative number, so `hasElapsed()` is `true` at once. The correct one reports `false`, stays `false` after 19 simulated seconds even though the counter has wrapped past `Long.MAX_VALUE`, and becomes `true` at exactly 20. Two's-complement subtraction gives the right difference across the wrap, which is why the difference form works. With the documented limit that differences spanning more than about 292 years are not computed correctly, the subtraction is safe for every realistic timeout.

## Choosing the source

| Question | Source | Example | Test double |
| --- | --- | --- | --- |
| Is this credential past its expiry date? | `Clock` | `ExpiringToken` | `SettableClock` |
| What is today's date in the customer's zone? | `Clock` with zone | billing day | fixed or settable clock |
| Has 30 seconds passed since the request began? | `Ticker` | `ElapsedTimeout` | `ManualTicker` |
| How long did this call take? | `Ticker` | latency metric | `ManualTicker` |
| Which event happened first across machines? | neither | needs ordering protocol | see [clocks and causality](/system/learn/clocks-and-causality/) |

The last row is a boundary: neither a `Clock` nor a `Ticker` orders events across processes, because separate machines' clocks are not synchronized exactly. That is a distributed-systems problem, treated in the linked system lesson, and not something an injected clock can repair.

## Trade-offs and when not to inject

Injection costs a constructor parameter and a test double. It pays off where time changes behaviour: expiry, retry back-off, rate limits, scheduling, idempotency retention (the [idempotency lesson](/java-lld/idempotent-commands-and-request-ids/) uses exactly this to test its 24-hour boundary). It does not pay off for a log line's timestamp or a one-off benchmark. Avoid a global "time provider" singleton: it reintroduces the hidden dependency, and parallel tests will fight over it. Pass the clock explicitly, and give each test its own.

A related caution: do not use `Thread.sleep` in a test to wait for a deadline to pass. If a unit under test sleeps internally, that wait is a second hidden clock, and the design should take a scheduler or ticker as well. Tests of real concurrent timing belong in a different, slower suite with generous bounds.

## Exercise

Implement a `RateLimiter` allowing at most `n` calls per sliding window of `w`, using a `Ticker`.

1. Decide what the stored timestamps are (ticker readings) and how expiry is computed (differences, not sums).
2. Test with a `ManualTicker` starting at `Long.MAX_VALUE - w/2` so the window straddles the wraparound.
3. Add a test proving the limiter ignores wall-clock changes by never being given a `Clock`.
4. Write down which of the two questions in this lesson each part of the limiter answers.

**Acceptance criteria:** no `Thread.sleep`, no `Instant.now()`, no `System.nanoTime()` call outside `Ticker.system()`, and the wraparound test fails if the comparison is rewritten as `now >= start + window`.

<details class="knowledge-check">
<summary>Why does the lesson use a Clock for token expiry but a Ticker for timeouts, and what two failures does it demonstrate?</summary>

Expiry is a calendar question: "is now at or after this absolute instant?" belongs to the injected wall clock, which tests can set. A timeout is an elapsed-time question, and `System.nanoTime` is documented as usable only for measuring elapsed time, with differences meaningful and an arbitrary origin. A wall-clock timeout breaks when the clock steps: stepped back one hour it never fires, stepped forward a day it fires immediately. An absolute comparison `now >= start + timeout` breaks when the counter nears `Long.MAX_VALUE`: the deadline overflows and the timeout fires at once, while `now - start >= timeout` stays correct.

For the exercise: store ticker readings, compare differences, and show the wraparound test fails when the comparison uses a sum.

</details>

**Takeaway:** inject a `Clock` where the question is about the calendar and a separate `Ticker` where it is about elapsed time, compare differences rather than sums, and let tests move time by hand instead of waiting for it.

Evidence: [ElapsedTimeout.java](/examples/java-lld/src/main/java/lld/m07/clocksasdependenciesandmonotonictime/ElapsedTimeout.java), [ExpiringToken.java](/examples/java-lld/src/main/java/lld/m07/clocksasdependenciesandmonotonictime/ExpiringToken.java), [Ticker.java](/examples/java-lld/src/main/java/lld/m07/clocksasdependenciesandmonotonictime/Ticker.java), [ManualTicker.java](/examples/java-lld/src/main/java/lld/m07/clocksasdependenciesandmonotonictime/ManualTicker.java), [SettableClock.java](/examples/java-lld/src/main/java/lld/m07/clocksasdependenciesandmonotonictime/SettableClock.java), [WallClockTimeout.java](/examples/java-lld/src/main/java/lld/m07/clocksasdependenciesandmonotonictime/demo/WallClockTimeout.java) and [OverflowingDeadline.java](/examples/java-lld/src/main/java/lld/m07/clocksasdependenciesandmonotonictime/demo/OverflowingDeadline.java) (both broken on purpose), [ClockVersusTickerTest.java](/examples/java-lld/src/test/java/lld/m07/clocksasdependenciesandmonotonictime/ClockVersusTickerTest.java). Run `mvn -Dtest='lld.m07.clocksasdependenciesandmonotonictime.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 7 tests, 0 failures. Related: [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/), [instants, durations, dates and zones](/java-lld/instants-durations-dates-and-zones/).

## References

[^clock]: Oracle, [Clock (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Clock.html): the pluggable clock abstraction, best practice of passing a `Clock` into methods that need the time, `fixed` and `offset` clocks for testing, no guarantee that the result is the actual current instant, the requirement that implementations be thread-safe, and the warning that the default-zone factory hard-codes a dependency.
[^nanotime]: Oracle, [System.nanoTime (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/System.html#nanoTime()): usable only to measure elapsed time, arbitrary origin possibly negative, meaningful only as a difference within one JVM instance, differences spanning more than about 292 years are not computed correctly, and the documented timeout comparison `nanoTime() - startTime >= timeoutNanos`.
