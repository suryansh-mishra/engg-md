---
title: "Cohesion, coupling and the single-responsibility principle"
subtitle: "Split a class along the decisions that change independently, not along every verb it contains, and keep the splits you can justify with a real change."
description: "Take an invoice class that mixes tax rule, layout and delivery over shared mutable fields, split it into three collaborators, and record one split that was rejected because both halves change for the same reason."
readingTime: "12 min"
---

A class is **cohesive** when its parts change together and are used together. Two classes are **coupled** when a change in one forces a change in the other. The **single-responsibility principle** (SRP) is usually stated as "a class should have one reason to change". That sentence is a heuristic, not a measurement, and the honest way to use it is to ask a concrete question: *what real change would I make next, and how many classes would it touch?* This lesson builds the answer with one class that does too much, the three-way split it needs, and one split that is not worth making.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/cohesion-coupling-and-srp.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/cohesion-coupling-and-srp.svg" width="960" height="540" loading="lazy" alt="One InvoiceGod box with tax, layout and delivery inside and shared mutable fields, compared with an InvoiceService that calls a TaxCalculator and an InvoiceFormatter and writes to an Appendable, plus a rejected split of subtotal from tax." /></a>
  <figcaption>Figure 1. Three axes of change inside one class, then the same behavior separated; the dashed split of subtotal from tax was considered and rejected.</figcaption>
</figure>

## Why the unit of splitting is a decision

Parnas compared two ways of cutting a system into modules. One follows the flowchart, one module per processing step. The other starts, in his words, "with a list of difficult design decisions or design decisions which are likely to change", and designs each module to hide one such decision from the others.[^parnas] SRP is a small-scale application of that idea. A "reason to change" is only a useful phrase when it names a decision someone might revise: the tax rule, the invoice layout, where the text is sent. A verb in a method name is not a reason to change. "Add a line" and "compute a total" are two verbs that change together whenever the pricing model changes, so they belong together.

## The class that does everything

`InvoiceGod` is the starting point. It accepts lines, computes tax, builds the text and writes it into a `StringBuilder`, all over shared fields:

```java
public void addLine(String sku, int quantity, BigDecimal unitPrice) {
    LineItem line = new LineItem(sku, quantity, unitPrice);
    lines.add(line);
    subtotal = subtotal.add(line.total());
}

public void writeInvoice(String customer) {
    BigDecimal tax = subtotal.multiply(ratePercent).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
    out.append("INVOICE for ").append(customer).append('\n');
    // subtotal, tax and "lines N" appended here
}
```

It is short enough to read in one sitting, and for a throwaway script that would be fine. The trouble appears when the three decisions start moving independently.

- **Tax rule.** A new region rounds differently, or a threshold exempts small orders. The fix edits `writeInvoice`, next to string building.
- **Layout.** The business wants a total line and a different ordering. The fix edits the same method, next to arithmetic.
- **Delivery.** Invoices must go to a file or a socket instead of a `StringBuilder`. The fix changes the constructor and every method that touches `out`.

Each change has a small blast radius in lines but a large one in risk: a layout edit sits one typo away from the money calculation, and a reviewer must read both to be sure nothing leaked.

## A failure trace: state shared across invoices

The shared mutable fields cause a defect that has nothing to do with style. The test `godClassLeaksOneInvoiceIntoTheNext` reproduces it:

1. Create one `InvoiceGod` at 18 percent and add three pens at 1.10.
2. Call `writeInvoice("Asha")`. The output says `subtotal 3.30` and `lines 1`, which is correct.
3. The same instance is reused for the next customer. Nobody cleared `lines` or `subtotal`, because no method owns the invoice lifecycle.
4. Add one pad at 4.25 for Ben and call `writeInvoice("Ben")`.
5. Ben's invoice reads `subtotal 7.55` and `lines 2`. He is billed for Asha's pens as well as his own pad.

Nothing threw. The class has two jobs that need different lifetimes, an invoice-scoped list of lines and a long-lived rate, and one object cannot give both the right lifetime. Splitting by lifetime is as important as splitting by reason to change, and here the two coincide.

## The three-way split

The split follows the three decisions. Each part is small and none of them holds mutable state.

```java
public final class TaxCalculator {                 // reason to change: the tax rule
    public BigDecimal subtotal(List<LineItem> lines) { /* sum of line totals */ }
    public BigDecimal tax(List<LineItem> lines) {
        return subtotal(lines).multiply(ratePercent).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
    }
}

public final class InvoiceFormatter {              // reason to change: how it looks
    public String format(String customer, List<LineItem> lines, BigDecimal subtotal, BigDecimal tax) { /* text */ }
}

public final class InvoiceService {                // reason to change: the workflow
    public void write(String customer, List<LineItem> lines, Appendable destination) throws IOException {
        List<LineItem> snapshot = List.copyOf(lines);
        destination.append(formatter.format(customer, snapshot, taxes.subtotal(snapshot), taxes.tax(snapshot)));
    }
}
```

Several choices here are deliberate. `LineItem` is an immutable record whose compact constructor rejects blank SKUs, non-positive quantities and negative prices, so a bad value is stopped at the boundary instead of travelling into the arithmetic. Money is `BigDecimal` with an explicit `RoundingMode.HALF_UP` at the cent, never `double`. `InvoiceService` takes the lines as an argument and copies them, so there is no hidden accumulation between calls. The destination is an `Appendable`, the smallest interface that expresses "somewhere text goes": a test passes a `StringBuilder`, production passes a `Writer`, and the service does not learn which.

The effect shows in the tests. `taxRuleIsTestableWithoutFormattingOrOutput` asserts subtotal 7.55 and tax 1.36 at 18 percent without building a string. `layoutIsTestableWithoutAnyArithmetic` hands the formatter ready-made numbers and compares an exact text block ending in `total 8.91`. `serviceInvoicesAreIndependentOfEachOther` writes two invoices through one service and checks each destination carries only its own subtotal. `collaboratorsHoldNoMutableState` checks by reflection that every field of the three classes is `final`, which turns "no shared state" from an intention into a failing build if someone adds a mutable field later.

## The split I rejected

The first draft had a fourth class, a `SubtotalCalculator`, with `TaxCalculator` taking its result as an argument. It reads like cleaner SRP: summing lines is one job and applying a rate is another. It was rejected for a specific reason. Tax is defined as a percentage of the subtotal, and every change anyone could name touches both: a tax-exempt category changes which lines are summed for tax purposes, a new rounding rule changes the subtotal that is rounded. The two classes would always be edited together, which is the definition of a single reason to change. Splitting them would add a constructor, a field, an interface to keep in agreement and a wiring line, in exchange for a flexibility nobody asked for. The rejection is written next to the code so the next reader does not "fix" it.

## Trade-offs of splitting

| Question | One class | Split by decision |
| --- | --- | --- |
| Files touched by a layout change | One, but it also holds the money code | One, and money code is out of reach |
| Unit-testing the tax rule | Needs output plumbing | A plain function call |
| Shared mutable state | Easy to introduce and hard to see | Excluded by `final` fields and a reflection test |
| Reading the whole feature | One screen | Three files plus the wiring |
| Cost of a wrong split | None | Extra coordination every time both parts change |
| Fits when | One author, one change axis, a short life | Different people or schedules change the parts |

## When not to split

SRP applied mechanically turns a ten-line class into six files with one method each, all of which change in lockstep. Signs you have gone too far: you need to open three files to follow one rule; two classes always appear together in every commit; you introduced an interface with exactly one implementation and no test that needs a second; the constructor of the coordinating class has grown a parameter for every tiny part. In those cases the collaborators are really one responsibility and should be merged back. A small data holder with its own invariants, such as `LineItem`, is also not a candidate for splitting its validation from its fields, because the invariant is the reason the type exists. Do not pre-split for a future that has no named change. Wait for the second reason to change, then cut along it.

## Exercise

Take a `ReportJob` class that reads rows from a list, filters them by a threshold, formats a CSV and appends to an `Appendable`, using instance fields for the current rows.

1. List the decisions that could change independently, and for each name the next realistic change.
2. Split the class into at most three collaborators plus a coordinator and remove the instance field that holds per-run rows.
3. Write one test per collaborator that needs no other collaborator, and one test that runs the coordinator twice on one instance and proves the second run is unaffected by the first.
4. Write down one split you considered and rejected and the change that would reverse your decision.

**Acceptance criteria:** every collaborator field is final; no collaborator is tested through another; the two-run test fails against the original class; and the rejected split names a concrete change that would make it worthwhile.

<details class="knowledge-check">
<summary>Why was the subtotal calculator not split from the tax calculator, and what defect did the god class have besides poor style?</summary>

Tax is a percentage of the subtotal, and every nameable change, such as an exempt category or a rounding rule, touches both computations, so they share one reason to change and splitting them only adds wiring. The god class also carried invoice-scoped state, the line list and running subtotal, in a long-lived object, so a second invoice inherited the first one's lines and billed the second customer for items they never ordered.

For the exercise: the decisions are the filter threshold, the CSV layout and the destination; the two-run test is the one that fails against the original; the rejected split is whichever pair you can show is always edited together.

</details>

**Takeaway:** split along decisions that change independently and along lifetimes that differ, test each part without the others, and refuse any split you cannot justify with a named change.

Evidence: [TaxCalculator.java](/examples/java-lld/src/main/java/lld/m05/cohesioncouplingandsrp/TaxCalculator.java), [InvoiceFormatter.java](/examples/java-lld/src/main/java/lld/m05/cohesioncouplingandsrp/InvoiceFormatter.java), [InvoiceService.java](/examples/java-lld/src/main/java/lld/m05/cohesioncouplingandsrp/InvoiceService.java), [LineItem.java](/examples/java-lld/src/main/java/lld/m05/cohesioncouplingandsrp/LineItem.java), [InvoiceGod.java](/examples/java-lld/src/main/java/lld/m05/cohesioncouplingandsrp/demo/InvoiceGod.java). Run `mvn -Dtest='lld.m05.cohesioncouplingandsrp.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 7 tests, 0 failures. Related: next lesson [the open-closed principle and extension points](/java-lld/ocp-and-extension-points/), earlier [aggregates and ownership](/java-lld/aggregates-and-ownership/), [monoliths and service boundaries](/system/learn/monoliths-and-service-boundaries/).

## References

[^parnas]: D. L. Parnas, *On the Criteria To Be Used in Decomposing Systems into Modules* (1972), conclusion: begin with a list of difficult design decisions or decisions likely to change and hide each in a module, rather than decomposing along a flowchart. Read in the PDF text form. The "one reason to change" wording of SRP is a later popularisation that this lesson uses as a heuristic; its original text was not read for this lesson.
