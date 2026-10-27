---
title: "Aggregates and ownership"
subtitle: "Draw the consistency boundary around the rules that must hold atomically, refer to everything else by identity, and accept eventual consistency across the line."
description: "Compare two designs for a seminar-enrollment rule pair: two small aggregates with optimistic versioning and compensation, versus one large aggregate that is atomic but conflicts on unrelated work."
readingTime: "13 min"
---

Once a model has several entities, the next question is which ones may change together. An **aggregate** is a cluster of objects treated as one unit for changes, with one entity, the **root**, as the only entry point. Fowler's summary of the idea is that references from outside the aggregate should go only to the root, and that the root can then ensure the aggregate's invariants hold; he adds that transactions should not cross aggregate boundaries.[^fowler] Vernon's design rules refine this into a method: find the **true invariants**, put exactly the data needed to protect them inside one boundary, and refer to other aggregates by identity.[^vernon1][^vernon2]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/aggregates-and-ownership.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/aggregates-and-ownership.svg" width="960" height="540" loading="lazy" alt="Two small aggregates referencing each other by id with a six-step lost-race timeline, compared with one large Registrar aggregate where unrelated writes share a single version." /></a>
  <figcaption>Figure 1. Small aggregates give concurrency and need compensation across the boundary; one large aggregate is atomic but unrelated writes conflict on its single version.</figcaption>
</figure>

## The scenario with two rules

A university runs seminars. Two rules apply:

1. A seminar never holds more students than its capacity.
2. A student takes at most two seminars.

Rule 1 is a statement about one seminar's seat list. Rule 2 is a statement about one student's list. Neither rule needs data from the other kind of object, so these are two separate true invariants. The shared fact, "Asha is in SQL", appears on both sides, and keeping those two copies in agreement is a different, weaker kind of requirement.

## Design A: two small aggregates

`Seminar` owns its seat list and enforces capacity. `Student` owns its load and enforces the two-seminar cap. Each refers to the other only by a typed identifier, `StudentId` and `SeminarId`, never by object reference.

```java
public void admit(StudentId student) {            // on Seminar
    if (enrolled.contains(student)) throw new IllegalStateException(/* ... */);
    if (enrolled.size() == capacity) throw new SeminarFullException(id);
    enrolled.add(student);
}
public Set<StudentId> enrolled() {
    return Collections.unmodifiableSet(enrolled);  // callers cannot bypass admit()
}
```

The read accessor returns an unmodifiable view, so the only way to add a student is through `admit`, which holds the check. That is what "only the root is reachable" means in code.

Each aggregate is saved through a `VersionedStore`, a small in-memory stand-in for a repository with optimistic concurrency. A `load` returns a copy and the version it saw; a `save` succeeds only if the stored version still equals the expected one, otherwise it throws `StaleVersionException`. An application service ties the two together:

```java
public void enroll(StudentId studentId, SeminarId seminarId) {
    var student = students.load(studentId);
    var seminar = seminars.load(seminarId);
    student.value().join(seminarId);
    seminar.value().admit(studentId);
    students.save(studentId, student.value(), student.version());
    try {
        seminars.save(seminarId, seminar.value(), seminar.version());
    } catch (VersionedStore.StaleVersionException lost) {
        // compensate: undo the student side, then report the loss
        var current = students.load(studentId);
        current.value().leave(seminarId);
        students.save(studentId, current.value(), current.version());
        throw lost;
    }
}
```

Two saves are two separate commits, so there is a window between them. This is the "eventual consistency outside the boundary" that Vernon says to accept for rules that span aggregates.[^vernon2] The compensation narrows the window but is not free of failure: the compensating save can itself lose a race or fail, so the method lets exceptions propagate rather than pretending to guarantee success. A production system would make the compensation retryable or record it durably, which is beyond this in-memory example and a limitation worth knowing.

## A failure trace: the lost race

The test `designA_lostRaceOnTheSeminarCompensatesTheStudentSide` reproduces the conflict deterministically with a hook that runs between load and save, so no sleeping or thread timing is involved:

1. The service loads Asha (version 1) and the SQL seminar (version 1).
2. Before it saves anything, the hook admits another student, Chi, to SQL through a separate load and save. SQL is now version 2.
3. The service saves Asha: her version is current, so this commits as version 2.
4. The service tries to save SQL with expected version 1. The stored version is 2, so `StaleVersionException` is thrown.
5. The `catch` block removes SQL from Asha's list. After compensation, Asha holds no seminars and SQL contains Chi, which is the correct outcome.

Without optimistic versioning, step 4 would silently overwrite Chi's enrollment with a copy that does not contain her, and a seat would vanish. The version check turns a silent lost update into a loud, retryable failure.

## Design B: one big aggregate

The alternative is a single `Registrar` that owns every seminar, every capacity and every enrollment in two maps. Both rules are checked in one method against one object, so both hold atomically:

```java
public void enroll(StudentId student, SeminarId seminar) {
    // ... look up seated and load
    if (seated.size() == capacity) throw new Seminar.SeminarFullException(seminar);
    if (load.size() == Student.MAX_SEMINARS) throw new Student.LoadExceededException(student);
    seated.add(student);
    load.add(seminar);
}
```

Nothing can observe a half-applied enrollment, and there is no compensation code. The cost shows up under concurrency. The `Registrar` is a single versioned unit, so `designB_unrelatedEnrollmentsStillConflictBecauseOneObjectIsOneVersion` loads it twice, enrolls Asha in SQL on one copy and Ben in Go on the other, saves the first, and watches the second save fail. The two enrollments touch different seminars and different students, but they conflict because they share a version. Vernon's first essay describes exactly this outcome for a large-cluster aggregate: concurrent edits to unrelated parts collide on a single version, and the cluster also grows heavy to load.[^vernon1] The paired test `designA_unrelatedEnrollmentsDoNotConflict` shows the same two enrollments succeeding in Design A.

## False invariants

Design B looks attractive because it makes every rule atomic. Vernon calls the rules that justify a large boundary but are not really required to be instantly consistent "false invariants".[^vernon1] Ask of each cross-object rule whether the business would tolerate a short delay or a retry. "A student never exceeds two seminars" might be a real rule that a late conflict can reject. "The count shown on the dashboard equals the sum of seat lists" is almost never a true invariant. Only invariants that truly cannot be violated, even briefly, should force data into one aggregate.

## Choosing boundaries

| Question | Small aggregates | One large aggregate |
| --- | --- | --- |
| Which rules are atomic? | Each aggregate's own | All of them |
| Unrelated concurrent writes | Do not conflict | Conflict on one version |
| Rules that span aggregates | Eventually consistent, with compensation | Enforced instantly |
| Load and save size | Only what the use case touches | The whole cluster |
| Failure to design for | Partial completion between saves | Contention and retries |
| Prefer when | Rules are mostly per-object | A cross-object rule truly cannot lag |

## When not to build aggregates

Aggregates are a tool for concurrent mutation of shared state. A short-lived script with a single user does not need versioned stores or identity references; a plain object graph is fine. A read-only report that joins seminars and students should not go through aggregate roots at all, and a query against the data store is the more direct design. Do not split into aggregates before you have found the invariants: splitting without knowing the rules just creates compensation code for rules nobody needed.

## Exercise

Model a `Warehouse` with `Bin` (capacity of units) and `Order` (needs quantity of a product from bins).

1. Decide which rule is a true invariant (bin never negative) and which is eventually consistent (order allocated across bins).
2. Implement two aggregates with identity references and an application service with a deterministic race hook like the one used here.
3. Write a test where a competing write lands between load and save and assert the stale save throws and compensation restores the first aggregate.
4. Write a second test showing the same two unrelated updates succeeding.

**Acceptance criteria:** neither aggregate holds an object reference to the other; the stale-save test passes without `Thread.sleep`; compensation restores state exactly; and a comment or test name states which rule you decided could lag and why.

<details class="knowledge-check">
<summary>Why does Design A need compensation and Design B does not, and what does B give up?</summary>

Design A commits two aggregates in two saves, so the second save can fail after the first has committed; the service therefore undoes the first save, and that undo can itself fail. Design B changes one object in one save, so both rules are atomic and there is no partial state. B gives up concurrency: unrelated enrollments share one version, so one of two concurrent writers always gets a stale-version failure, and every load and save moves the whole registrar.

For the exercise: the bin-never-negative rule lives inside `Bin`; allocation across bins is the lagging rule; the race test asserts a `StaleVersionException` and a restored first bin.

</details>

**Takeaway:** write each rule down, ask whether it must hold atomically, and draw one boundary per true invariant; reference across boundaries by id, and design the cross-boundary path for partial failure instead of hoping it never happens.

Evidence: [Seminar.java](/examples/java-lld/src/main/java/lld/m04/aggregatesandownership/Seminar.java), [Student.java](/examples/java-lld/src/main/java/lld/m04/aggregatesandownership/Student.java), [VersionedStore.java](/examples/java-lld/src/main/java/lld/m04/aggregatesandownership/VersionedStore.java), [EnrollmentService.java](/examples/java-lld/src/main/java/lld/m04/aggregatesandownership/EnrollmentService.java), [Registrar.java](/examples/java-lld/src/main/java/lld/m04/aggregatesandownership/Registrar.java). Run `mvn -Dtest='lld.m04.aggregatesandownership.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 6 tests, 0 failures. Related: [transaction boundaries](/system/learn/transaction-boundaries/), [locks and deadlocks](/system/learn/locks-and-deadlocks/), previous lesson [invariants and illegal states](/java-lld/invariants-and-illegal-states/).

## References

[^fowler]: Martin Fowler, [DDD Aggregate](https://martinfowler.com/bliki/DDD_Aggregate.html): an aggregate is treated as a unit for data changes; references from outside should go only to the root, which can ensure invariants; transactions should not cross aggregate boundaries.
[^vernon1]: Vaughn Vernon, *Effective Aggregate Design Part I: Modeling a Single Aggregate* (DDD Community essay, PDF): rule "Model True Invariants in Consistency Boundaries"; a large-cluster aggregate fails under concurrent use because of version conflicts, and false invariants inflate boundaries. Read in the PDF form.
[^vernon2]: Vaughn Vernon, *Effective Aggregate Design Part II: Making Aggregates Work Together* (PDF): rules "Reference Other Aggregates by Identity" and "Use Eventual Consistency Outside the Boundary".
