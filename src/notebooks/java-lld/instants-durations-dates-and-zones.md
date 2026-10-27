---
title: "Instants, durations, dates and zones"
subtitle: "Store a point on the timeline as an Instant, apply a zone only at the edges, and decide explicitly what a day, a gap and an overlap mean."
description: "Model billing boundaries with java.time: Instant versus LocalDateTime versus ZonedDateTime, Duration versus Period, civil days of 23, 24 and 25 hours, and an explicit policy for local times that do not exist or occur twice, all backed by JDK 21 tests for Paris and New York."
readingTime: "16 min"
---

Time bugs are rarely about arithmetic and nearly always about vocabulary. "Midnight", "a day later", "March" and "9 a.m. on Sunday" each mean different things depending on whether you are talking about a point on the global timeline or a reading on a wall clock in a particular city. The `java.time` API separates these ideas into different types, which is the first piece of design you get for free. The second piece, which you must supply, is a rule for the moments when a wall clock is ambiguous. This lesson builds a small billing calendar that keeps storage in one type, applies a zone only at the edges, and makes the awkward cases (days that are 23 or 25 hours long, local times that never happen or happen twice) explicit and tested.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/instants-durations-dates-and-zones.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/instants-durations-dates-and-zones.svg" width="960" height="540" loading="lazy" alt="Two timelines for the Paris autumn change on 26 October 2025. The top line is UTC with instants 00:30Z and 01:30Z one hour apart. Below it the Paris wall clock reads 02:30 at both instants, once with offset plus two and once with offset plus one. A second strip shows the spring change, where wall times 02:00 to 02:59 do not exist, and lists the length of the civil day for Paris and New York." /></a>
  <figcaption>Figure 1. One wall-clock reading, 02:30, maps to two instants in the autumn overlap and to none in the spring gap; the civil day is 25 hours or 23 hours on those dates.</figcaption>
</figure>

## Four types, four meanings

The package documentation for `java.time` describes the split. An `Instant` is a single instantaneous point on the timeline, stored as epoch seconds plus a nanosecond part, where a larger value is always later.[^instant] It has no zone and no calendar, so it is the right type for "when did this happen" and for anything you compare, sort or persist as a moment. A `LocalDateTime` is a date and time without a time zone; its documentation says it does not store or represent a zone and cannot represent an instant on the timeline without an offset or zone.[^ldt] It is the right type for "9:00 on 3 March" as a wall-clock reading, and the wrong type for an event that already happened. A `ZonedDateTime` combines a local date-time, a zone ID and an offset: the offset resolves ambiguous local values.[^zdt] A `ZoneId` identifies the *rules* used to convert between instants and local values, and the class documentation notes that the rules are defined by governments and change frequently, whereas the ID is stable.[^zoneid] That last fact will matter when we talk about future events.

A rule of thumb for design: **store and compare `Instant`s; apply a `ZoneId` only when turning a user's local date or time into an instant (input) or an instant into text a user reads (output).** `BillingCalendar` states this in its Javadoc and follows it: its methods are pure, take explicit zones as parameters, and never call the default zone or the system clock.

## Duration and Period are not the same thing

A `Duration` is an exact quantity of seconds and nanoseconds. A `Period` is a quantity of years, months and days. The `Period` documentation says the two differ in their treatment of daylight saving when added to a `ZonedDateTime`: a duration adds an exact number of seconds, so a duration of one day is always exactly 24 hours, whereas a period adds a conceptual day, trying to maintain the local time.[^period] The `ZonedDateTime` methods agree: `plusDays` operates on the local timeline and then converts back using the zone, while `plusHours` operates on the instant timeline, and the documentation states plainly that adding one day is not the same as adding 24 hours.[^zdt]

The test `plusDaysAndPlusHoursDisagreeAcrossAGap` shows it with New York's spring change on 9 March 2025. Starting from 18:00 on 8 March:

```java
ZonedDateTime before = ZonedDateTime.of(LocalDateTime.of(2025, 3, 8, 18, 0), NEW_YORK);
before.plusDays(1)   // 2025-03-09T18:00  (23 elapsed hours later)
before.plusHours(24) // 2025-03-09T19:00  (exactly 24 elapsed hours later)
```

Both are correct answers to different questions. "The same time tomorrow" for a recurring 18:00 job wants `plusDays`; "a 24-hour lease" wants `plusHours` or `Duration.ofDays(1)`. Choose by asking whether the requirement is written in calendar or elapsed terms, and put the choice in the method name, as `sameWallTimeNextDay` and `twentyFourHoursLater` do.

## How long is a day?

If a day is a civil day in a zone, it is not always 24 hours. `BillingCalendar.lengthOfDay` computes it as the real elapsed time between the start of a day and the start of the next:

```java
public static Instant startOfDay(LocalDate day, ZoneId zone) {
    return day.atStartOfDay(zone).toInstant();
}
public static Duration lengthOfDay(LocalDate day, ZoneId zone) {
    return Duration.between(startOfDay(day, zone), startOfDay(day.plusDays(1), zone));
}
```

The parameterized test `civilDayLengthDependsOnTheZoneAndTheDate` asserts, against the time-zone data bundled with the JDK used here, that Paris on 29 March 2025 is `PT24H`, on 30 March (spring forward) is `PT23H`, and on 26 October (fall back) is `PT25H`; New York is `PT23H` on 9 March and `PT25H` on 2 November; and Asia/Kolkata, which has no DST, is `PT24H` on the same 30 March. The month totals follow: Paris March 2025 is 31 × 24 − 1 = 743 hours and October is 745 hours. A usage charge computed as "days in month × 24 hours" is wrong by an hour in those months, and `usageSpanningTheSpringGapBillsTwentyThreeHoursOfMinutes` asserts that the whole day on 30 March bills 23 × 60 = 1,380 minutes when measured on the instant timeline. Note that `startOfDay` is not always midnight: the documentation of `LocalDate.atStartOfDay(ZoneId)` says it returns the earliest valid time according to the zone's rules, which may not be midnight, and in a gap it represents the instant just after the gap.[^ld]

These dates are facts about the time-zone database inside the JDK, not about Java. The IANA Time Zone Database describes itself as code and data representing the history of local time for many locations, updated periodically as political bodies change boundaries, offsets and daylight-saving rules.[^iana] The tests in this lesson pin 2025 transitions that are settled, but a test using a future date could change when the database updates; that is the same reason `ZoneId` holds an ID and not the rules themselves.

## Gaps and overlaps: decide, do not default

Two local readings are troublesome. In a **gap**, when clocks jump forward, some local times have no valid offset: in Paris on 30 March 2025, 02:00 to 02:59 never happens. In an **overlap**, when clocks go back, some local times have two valid offsets: in Paris on 26 October 2025, 02:00 to 02:59 occurs twice.[^zdt] A `ZonedDateTime` will pick an answer for you: in a gap it shifts the local time forward by the length of the gap, and in an overlap it uses the earlier offset (typically summer) or retains the previous offset where the method says so.[^zdt] Those defaults are reasonable and also silent, which is a hazard when the instant being chosen is a billing boundary or a deadline.

`BillingCalendar.resolve(LocalDateTime, ZoneId, Resolution)` makes the choice a parameter. `Resolution` has `REJECT` (throw for both a gap and an overlap), `EARLIER_OFFSET` and `LATER_OFFSET`. It asks the zone's `ZoneRules` for the valid offsets of the local value; one offset means no ambiguity, zero means a gap, and two means an overlap.

```java
List<ZoneOffset> offsets = rules.getValidOffsets(local);
if (offsets.size() == 1) return local.toInstant(offsets.get(0));
ZoneOffsetTransition transition = rules.getTransition(local);
if (offsets.isEmpty()) {   // gap
    if (policy == Resolution.REJECT) throw new NonexistentLocalTimeException(...);
    return local.plus(transition.getDuration()).toInstant(transition.getOffsetAfter());
}
return switch (policy) {   // overlap
    case REJECT -> throw new AmbiguousLocalTimeException(...);
    case EARLIER_OFFSET -> local.toInstant(transition.getOffsetBefore());
    case LATER_OFFSET -> local.toInstant(transition.getOffsetAfter());
};
```

The concrete results, asserted in `DstBoundaryTest`:

| Local time | Zone | Situation | Instants (UTC) |
| --- | --- | --- | --- |
| 2025-03-30 02:30 | Europe/Paris | gap | `REJECT` throws; shifted to 03:30 CEST = 01:30Z |
| 2025-10-26 02:30 | Europe/Paris | overlap | earlier 00:30Z (+02:00), later 01:30Z (+01:00) |
| 2025-03-09 02:30 | America/New_York | gap | shifted to 03:30 EDT = 07:30Z |
| 2025-11-02 01:30 | America/New_York | overlap | earlier 05:30Z, later 06:30Z |
| 2025-06-01 12:00 | Europe/Paris | ordinary | 10:00Z under every policy |

The overlap rows differ by exactly one hour, which is why `localTimeAloneCannotTellTheTwoOverlapInstantsApartButInstantsCan` also checks that two different instants both convert to the same `LocalDateTime` (02:30) with different offsets. That is the argument for storing the instant, or at least the offset, with any wall-clock reading you may need to interpret later. A related method, `ZonedDateTime.ofStrict`, rejects an offset that was never valid for the given local time; `strictConstructionRejectsAnOffsetThatWasNeverValidForThatLocalTime` shows it accepting +01:00 on the Paris overlap and throwing for +03:00 and for any offset on the gap. Use strict construction when reading a stored (local, offset, zone) triple back, so corrupt data fails loudly.

Which policy should billing choose? Rejecting suits input a human can fix; the earlier or later offset suits a batch job that must produce some instant deterministically. Document the choice beside the rule.

## A failure trace

A subscription renews "at 02:30 local time on the first of the period". A customer in Paris is billed for the renewal date 30 March 2025. The code builds `LocalDateTime.of(2025, 3, 30, 2, 30)` and calls `atZone(PARIS)`. No exception is raised; the library silently shifts the value to 03:30 local time, which is 01:30Z, so the renewal fires at a wall time the customer never configured. On 26 October the same code silently selects the earlier of the two 02:30 instants, which may not be the occurrence the customer meant, and nothing in the code records that a choice was made. Neither problem appears in a test run on any other date or in UTC. The fix is not cleverness: choose a policy, test the gap and overlap dates, and schedule on the instant timeline when the business rule allows ("every 30 days" rather than "02:30 local").

## Future events and changing rules

For an event that has already happened, an instant is complete. For a future appointment ("9:00 on 15 December in Berlin") the intent is a wall-clock time in a zone, and governments can change zone rules before the date arrives, so a precomputed instant can become wrong. Storing the local date-time and the zone ID, then resolving late, preserves the intent; storing only an instant preserves the elapsed time.

## Trade-offs and when not to over-engineer

Explicit zones add parameters. A system that only handles instants, such as log timestamps and TTLs, needs no zone at all: `Instant` plus `Duration` is the whole model. Reach for `ZoneId` and `Period` only where the requirement is written in civil terms, such as invoices per calendar month or recurring local schedules. Do not store `LocalDateTime` for events that already happened.

## Exercise

Add `nextOccurrence(LocalTime wallTime, ZoneId zone, Instant after, Resolution policy)` to `BillingCalendar`: the first instant strictly after `after` whose local time in `zone` is `wallTime`.

1. Specify what happens when `wallTime` falls in a gap on the candidate day (delegate to the policy) and when it falls in an overlap.
2. Test Paris and New York on both transitions in 2025, plus an ordinary day, with explicit expected instants.
3. Test that two consecutive occurrences across the spring change are 23 hours apart and across the autumn change are 25 hours apart.
4. Write down in a comment whether your method is safe to call with `after` inside the overlap hour, and test it.

**Acceptance criteria:** no use of the system clock or default zone; every expected instant is a literal; each policy has at least one failing-then-passing test.

<details class="knowledge-check">
<summary>Why do plusDays(1) and plusHours(24) disagree across a DST change, and what must a design decide for a local time in a gap or overlap?</summary>

`plusDays` works on the local timeline and then re-derives the offset, so it preserves the wall-clock time; `plusHours` works on the instant timeline, so it adds exactly 24 elapsed hours and the wall time can shift. On 9 March 2025 in New York, 18:00 on the 8th plus one day is 18:00, plus 24 hours is 19:00. A gap local time has no valid offset and an overlap local time has two, so the design must choose among rejecting, shifting forward, or picking the earlier or later offset, and test it with literal instants (Paris 02:30 gap → 01:30Z shifted; overlap → 00:30Z or 01:30Z).

For the exercise: delegate the gap and overlap days to `resolve`, assert literal instants, and check 23- and 25-hour spacings across the two transitions.

</details>

**Takeaway:** use `Instant` for moments, a zone only at the edges, `Duration` for elapsed time and `Period` for calendar time, and make the handling of a skipped or repeated wall-clock time a named, tested policy instead of a library default.

Evidence: [BillingCalendar.java](/examples/java-lld/src/main/java/lld/m07/instantsdurationsdatesandzones/BillingCalendar.java), [NonexistentLocalTimeException.java](/examples/java-lld/src/main/java/lld/m07/instantsdurationsdatesandzones/NonexistentLocalTimeException.java), [AmbiguousLocalTimeException.java](/examples/java-lld/src/main/java/lld/m07/instantsdurationsdatesandzones/AmbiguousLocalTimeException.java), [DstBoundaryTest.java](/examples/java-lld/src/test/java/lld/m07/instantsdurationsdatesandzones/DstBoundaryTest.java). Run `mvn -Dtest='lld.m07.instantsdurationsdatesandzones.*Test' test` from `public/examples/java-lld` with JDK 21. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 16 tests, 0 failures; the dates depend on the JDK's bundled time-zone data. Related: [clocks and causality](/system/learn/clocks-and-causality/), [clocks as dependencies and monotonic time](/java-lld/clocks-as-dependencies-and-monotonic-time/).

## References

[^instant]: Oracle, [Instant (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Instant.html): a single instantaneous point on the timeline, epoch seconds plus nanosecond-of-second, a larger value is always later.
[^ldt]: Oracle, [LocalDateTime (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/LocalDateTime.html): a date-time without a time zone; it does not store or represent a zone and cannot represent an instant without an offset or zone.
[^zdt]: Oracle, [ZonedDateTime (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/ZonedDateTime.html): gap and overlap definitions, the default resolution strategy, `plusDays` on the local timeline versus `plusHours` on the instant timeline, `ofStrict`, and `withEarlierOffsetAtOverlap` / `withLaterOffsetAtOverlap`.
[^zoneid]: Oracle, [ZoneId (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/ZoneId.html): an ID used to obtain the underlying `ZoneRules`; rules are defined by governments and change frequently while the ID is stable.
[^period]: Oracle, [Period (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Period.html) and [Duration](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/Duration.html): a duration of one day is exactly 24 hours; a period adds a conceptual day, trying to maintain the local time.
[^ld]: Oracle, [LocalDate (Java SE 21 & JDK 21)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/LocalDate.html): `atStartOfDay(ZoneId)` returns the earliest valid time on the date under the zone's rules, which may not be midnight.
[^iana]: IANA, [Time Zones](https://www.iana.org/time-zones): the Time Zone Database holds code and data for the history of local time and is updated periodically for changes to boundaries, offsets and daylight-saving rules.
