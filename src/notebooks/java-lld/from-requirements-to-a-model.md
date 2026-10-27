---
title: "From requirements to a model"
subtitle: "A model starts as a scope sheet: a few requirements, explicit non-goals, and a decision about which nouns are things and which are only descriptions."
description: "Turn a vague prompt into at most six testable requirements, at least three non-goals, and a candidate list of entities, values and rules, then check the model against a small Java coat-check implementation."
readingTime: "11 min"
---

A design prompt such as "build a coat check" is not yet a design problem. It is a short phrase that two people will read differently, and the code will encode whichever reading the author happened to pick. This lesson fixes that by writing down what is in scope, what is not, and which words in the prompt name things that need an identity.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/from-requirements-to-a-model.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/from-requirements-to-a-model.svg" width="960" height="540" loading="lazy" alt="A prompt narrowed by a scope sheet of five requirements and five non-goals, then each noun classified as class, record, not a type, or rejected." /></a>
  <figcaption>Figure 1. The scope sheet sits between the prompt and the types: it decides which nouns become classes, which become records, and which are not modeled.</figcaption>
</figure>

## Requirements, non-goals and candidates

A **requirement** is a sentence that a test can fail. A **non-goal** is a behavior you could plausibly be asked for and have decided not to provide, stated so the reader does not assume it. A **candidate** is a noun or verb from the requirements that might become a type or a method. Candidates are hypotheses; most of them will be demoted to a field or dropped.

| Term | Test for it | Where it ends up |
| --- | --- | --- |
| Requirement | Can I write a failing test from this sentence? | A test name and a method |
| Non-goal | Would a reasonable reader expect it? | A line in the scope sheet and a comment near the boundary |
| Entity candidate | Do I need to tell two with identical attributes apart? | A class with an identifier |
| Value candidate | Is "same attributes" the same thing? | A record |
| Attribute | Does it only describe something else? | A field |
| Rule | Is it a condition that must hold or a refusal? | An invariant or a precondition |

Writing the requirements first keeps the later steps honest. The earlier [requirements and invariants](/system/learn/requirements-and-invariants/) lesson separates features, safety invariants and operational targets for services; here the same split is applied inside one process, and the safety invariants are the ones the Java code will enforce.

## The coat-check drill

The prompt is "a cloakroom takes coats and gives them back". A scope sheet for it, small enough to fit in one glance:

1. A guest checks in one coat and receives a ticket whose number is unique within this coat check.
2. There is a fixed number of hooks. Check-in fails when none is free, and nothing changes.
3. A coat is returned only against an active ticket, and returning it frees the hook.
4. A ticket works once.
5. Staff can see how many hooks are in use.

Non-goals: recovering a lost ticket, tips or payments, surviving a restart, more than one cloakroom, and concurrent use from several threads. Each one is a real feature of some cloakroom; naming it prevents a half-built version from creeping in. The last one matters most for the Java: because concurrency is declared out of scope, the class can say it is not thread-safe and keep plain fields, instead of carrying a lock whose purpose nobody can state.

The executable version of this sheet is a record whose constructor rejects a sheet with zero or more than six requirements, fewer than three non-goals, blanks, duplicates, or a sentence that appears on both lists.[^records-compact] The limit is a forcing function. A seventh requirement means the prompt is two designs, and the way to find out is to try to cut one.

## From nouns to types

Reading the five sentences, the nouns are *guest*, *coat*, *ticket*, *hook*, *coat check* and *staff*. Taking each through the table:

- **Coat check** is the object that owns the rules (capacity, ticket numbering, single use). It becomes the class that every operation goes through.
- **Ticket** needs a number, and "same number" is "same ticket": a value, so a record. Its number must be positive, which the compact constructor checks.
- **Coat** is described by text. Two black wool coats are two coats, so a description alone must not be an identity. In this scope the coat check never needs to look a coat up by anything other than its ticket, so it stays a record the system stores and returns, and the *ticket* is what carries identity.
- **Hook** is not a type at all. Requirement 2 only needs a count. Modeling a hook class with a number and an occupied flag would add a second way for the count to disagree with the contents. The capacity is an integer and the occupancy is the size of the map.
- **Guest** appears in the prompt but in no requirement. It is a candidate rejected by the scope sheet, and that is a good outcome rather than an omission.
- **Staff** only appears in requirement 5, which is a read-only count.

The verbs map the same way: *check in* and *retrieve* become methods, *see occupancy* becomes a query, and *is full* is a refusal rather than a method of its own.

```java
public Ticket checkIn(Coat coat) {
    Objects.requireNonNull(coat, "coat");
    if (hung.size() == hooks) {
        throw new NoFreeHookException(hooks);
    }
    Ticket ticket = new Ticket(nextNumber++);
    hung.put(ticket, coat);
    return ticket;
}
```

The refusal comes before any mutation, so a full coat check leaves the counter and the map as they were. Requirement 2 said "nothing changes", and the order of statements is how Java keeps that promise. The next-ticket counter is a design decision worth hiding: if tickets later become random tokens, nothing outside this class has to change, which is the kind of decision-hiding Parnas argued should drive the boundaries of a module.[^parnas]

## A failure trace: description as identity

The tempting first model is a map from the coat's description to the guest:

1. Two guests arrive with a "black wool" coat.
2. The model stores `ownerByDescription.put("black wool", "guest-A")`, then `put("black wool", "guest-B")`.
3. `Map.put` replaces the old mapping when the key is already present, so the first guest's entry is gone.[^map-put]
4. The count of coats on hooks reads 1 while two coats hang there, and guest A's coat can now only be returned to guest B.

Nothing throws. The code compiles, passes a single-guest test, and fails only when the input contains a duplicate. The `demo` package contains exactly this broken model, and a test asserts the symptom, so the failure is demonstrated and bounded. The fix is not a better key; it is deciding what carries identity. A ticket does, because the coat check issues it and guarantees its uniqueness.

## Edge cases the sheet should force

A scope sheet is useful when it produces decisions you would otherwise make by accident:

- **Retrieving the same ticket twice.** The first retrieval removes the entry, so the second finds nothing and throws `UnknownTicketException`. Treating "used" and "never issued" identically is deliberate: the model has no requirement to distinguish them.
- **A forged ticket.** `new Ticket(1)` is a legal expression, since a ticket is just a number. Forgery resistance is a non-goal; a real system would sign tickets or keep them unguessable. Writing the non-goal means the test suite does not pretend otherwise.
- **Null and blank input.** These are programming errors, not business refusals, so they throw `NullPointerException` or `IllegalArgumentException` immediately.
- **Capacity of zero.** A coat check with no hooks can never satisfy requirement 1, so the constructor refuses it.

## Choosing how much to model

| Choice | Gain | Cost | Prefer when |
| --- | --- | --- | --- |
| Count of hooks as an `int` | One source of truth for occupancy | Cannot say *which* hook | Hook identity is not a requirement |
| A `Hook` class per hook | Can add per-hook state, such as "broken" | A second copy of occupancy that can disagree | A requirement mentions a specific hook |
| Ticket as a record | Equality and hashing for free, immutable | Anyone can construct one | Forgery is a non-goal |
| Ticket issued by an opaque token service | Harder to forge | A dependency and a failure mode | Forgery is a requirement |
| Skip the model, write the method | Least code | Rules scatter across callers | The whole task is one function |

The last row is a genuine option. If the requirement is "return the next free number", a class with a scope sheet is more ceremony than the problem deserves. Modeling pays when there is state with rules that several operations must agree on.

## Exercise

Run the same drill for a bike-rental stand with the prompt "a stand lends bikes to riders".

1. Write a scope sheet with at most six requirements and at least three non-goals, and check it against the `ScopeSheet` rules by constructing one in a test.
2. List every noun and verb as a candidate and mark each as entity, value, attribute, rule or rejected, with one sentence of reasoning.
3. Implement only the operations needed for your requirements, in one class, and write one test per requirement plus one test per non-goal that proves the boundary (for example, that a second concurrent borrow is not supported and is documented as such).

**Acceptance criteria:** no class exists that no requirement needs; every requirement has a test that fails if the behavior is removed; a full or empty stand leaves state unchanged after a refused operation; and one candidate is explicitly rejected with a reason.

<details class="knowledge-check">
<summary>Why is the hook not a class in the coat-check model, and what would make it one? Also, what does the second "black wool" check-in do in the description-keyed model?</summary>

Requirement 2 needs only a count, so the capacity is an integer and occupancy is the map size; a hook class would hold a second copy of occupancy that could disagree with the map. It becomes a class when a requirement mentions a specific hook, such as taking a hook out of service. In the description-keyed model the second `put` replaces the first entry, because the key is already present; the map then holds one entry for two coats and the first guest's coat is lost without any exception.

For the exercise: a good answer rejects at least one candidate (for example the rider's full profile), lists non-goals such as payments and bike repair, and has refusal tests that assert state is unchanged.

</details>

**Takeaway:** write the requirements and the non-goals before any class, turn each noun into an entity, a value, an attribute or a rejection, and let the scope sheet tell you which rules the code must enforce and which problems it may ignore.

Evidence: the code in this lesson is in [CoatCheck.java](/examples/java-lld/src/main/java/lld/m04/fromrequirementstoamodel/CoatCheck.java), [ScopeSheet.java](/examples/java-lld/src/main/java/lld/m04/fromrequirementstoamodel/ScopeSheet.java) and the broken [DescriptionKeyedCoatCheck.java](/examples/java-lld/src/main/java/lld/m04/fromrequirementstoamodel/demo/DescriptionKeyedCoatCheck.java). Run it with `mvn -Dtest='lld.m04.fromrequirementstoamodel.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 6 tests, 0 failures.

## References

[^records-compact]: OpenJDK, [JEP 395: Records](https://openjdk.org/jeps/395), section on compact canonical constructors, read in full: the compact form declares the parameters implicitly and assigns the fields at the end, so the body is the place to validate and normalize. The JDK 21 [`Record` API](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Record.html) describes a record as a shallowly immutable, transparent carrier for a fixed set of values.
[^parnas]: D. L. Parnas, [On the criteria to be used in decomposing systems into modules](https://www.win.tue.nl/~wstomv/edu/2ip30/references/criteria_for_modularization.pdf), conclusion: begin with a list of difficult design decisions or decisions likely to change, and design each module to hide one. The application to ticket numbering is this lesson's own analysis.
[^map-put]: JDK 21 API, [`Map.put`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Map.html): if the map previously contained a mapping for the key, the old value is replaced by the specified value.
