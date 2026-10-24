---
title: "Requirements and invariants"
subtitle: "Separate what the system does, what must never be false, and what it must measurably achieve."
description: "Split a request such as 'reserve a book' into a feature, a safety invariant, and a measurable operational target, and see why each is verified differently."
readingTime: "6 min"
---

"Let a member reserve a copy of book 42" is one sentence, but it hides three different kinds of requirement. Each one is checked in a different way, so they need to be written down separately before any component is chosen.

## Three kinds of requirement

A **feature** is something a user can do: search the catalog, reserve a copy, cancel a reservation. A **safety invariant** is a statement that must be true in every reachable state, including under concurrent requests, retries, and crashes. An **operational target** is a measurable level of service, such as how fast, how often a request succeeds, how long data is kept, or how much data loss is tolerable.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/measurement/three-kinds-of-requirements.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/measurement/three-kinds-of-requirements.svg" width="960" height="540" loading="lazy" alt="Three-column table for a library reservation service. Feature: reserve or cancel a copy, checked by a scenario test. Safety invariant: a copy has at most one active reservation, which must never be false and is enforced where concurrent changes meet. Operational target: a measured ratio over a stated population and window." />
  </a>
  <figcaption>The three kinds fail differently, so they are checked differently.</figcaption>
</figure>

Reliability is a bundle of such expectations: the application does what the user expected, performs well enough under the expected load and data volume, and prevents unauthorized access.[^ddia-reliability]

## An invariant is enforced where changes meet

"A copy has at most one active reservation" is not a target to hit 99.9% of the time. A request that checks "is the copy free?" in application code and then inserts can be raced by a second request that checked before the first inserted. The rule has to be enforced at the point where concurrent changes are serialized. In PostgreSQL, a partial unique index enforces uniqueness only among rows that satisfy its predicate, which fits "one row per copy among active reservations":[^pg-partial]

```sql
CREATE UNIQUE INDEX one_active_reservation_per_copy
  ON reservations (copy_id)
  WHERE status = 'active';
```

The invariant also constrains failure paths. If a caller times out, it does not know whether the insert committed (see [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/)), so a retry must not be able to create a second active reservation. An acknowledgment is only a promise about state the database has committed (see [Reads, writes, and commit](/system/learn/reads-writes-and-commit/)).

## Choose targets from consequences

Failures differ in consequence. A catalog page that renders slowly and a reservation granted to two members are not the same kind of problem, and a service that exposes one member's data to another is worse than one that omits a cover image.[^risk] Decide which failures are unacceptable (they become invariants) and which are tolerable at some measured rate (they become targets). Targets are chosen from what users need and what each increment of reliability costs, not from the highest number that can be stated.[^risk]

A target must be testable. Rewrite each vague wish until it names a population, a measurement point, and a window:

| Vague | Testable form (example values) |
| --- | --- |
| "Reservations are reliable" | No copy ever has two active reservations. A reservation acknowledged to the caller is still present after the database restarts. |
| "The catalog is fast" | 99% of `GET /books/{id}` requests complete in under 300 ms, measured at the load balancer, over 28 days. |
| "Keep history" | Cancelled reservations are retained for 2 years. |

Start by naming the users and the common tasks they perform,[^workbook] then work back to indicators: beginning from what is easy to measure tends to produce less useful objectives than beginning from what users care about.[^slo-book]

## Record scope and unknowns

Before a design exists, write down the required features, the expected user population and growth, and the technology constraints already fixed, and keep the assumptions you had to make, because designing before the questions are asked tends to produce the wrong system.[^xu-scope] For this service the list might say: no payments; one branch; about 50,000 daily active members (an assumption, not a measurement); and open questions such as "how many active reservations may one member hold?"

**One useful question:** the rule "a member may hold at most three active reservations" is added. Is it a feature, an invariant, or a target, and where could two concurrent requests break it?

<details class="knowledge-check">
<summary>Show answer</summary>

It is an invariant: it must never be false. Two concurrent reservation requests for the same member can each count two existing reservations and both insert, leaving four. It has to be enforced where those requests are serialized, for example by locking the member's row or by a constraint, rather than only by a count in application code.

</details>

## Takeaway

Write features as scenarios, invariants as statements that must always hold, and targets as measurements with a population and a window. Only then decide what enforces or measures each one.

## References

[^ddia-reliability]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, supplied edition, ch. 2, "Reliability and Fault Tolerance," printed p. 43; supplied PDF p. 67. Supports the list of reliability expectations (correct function, adequate performance under expected load, prevention of unauthorized access) and the definition of failure as the system as a whole not providing the required service.
[^pg-partial]: PostgreSQL documentation, ["11.8. Partial Indexes"](https://www.postgresql.org/docs/current/indexes-partial.html), "Setting up a Partial Unique Index." Supports that a unique partial index enforces uniqueness among only the rows that satisfy the index predicate.
[^risk]: Betsy Beyer et al., Site Reliability Engineering, ["Embracing Risk"](https://sre.google/sre-book/embracing-risk/). Supports that different failures have different consequences (the contact-management example of rendering failures versus exposing private data), that reliability has cost, and that a target should balance risk against business goals rather than maximize uptime.
[^workbook]: Betsy Beyer et al., The Site Reliability Workbook, ["Implementing SLOs"](https://sre.google/workbook/implementing-slos/). Supports starting from who the users are and their common tasks, and that 100% is the wrong reliability target.
[^slo-book]: Betsy Beyer et al., Site Reliability Engineering, ["Service Level Objectives"](https://sre.google/sre-book/service-level-objectives/), "Objectives in Practice." Supports starting from what users care about rather than what can be measured, and that objectives should state how they are measured and the conditions under which they hold.
[^xu-scope]: Alex Xu, System Design Interview: An Insider's Guide, second edition, supplied PDF, ch. 3, "Step 1 - Understand the problem and establish design scope," supplied PDF p. 43 (no printed folio verified). Supports clarifying required features, user count and growth, and the existing technology stack, and writing down assumptions, before designing.
