---
title: "Whiteboard diagrams and narration"
subtitle: "Draw eight things in a fixed order in ten minutes and say one claim with each. What goes on the board, what stays in code, how to narrate a decision while drawing, and a checklist that turns a recording into specific problems."
description: "A drill for diagram-only LLD walkthroughs in Java 21 terms: the eight-step whiteboard sequence, the spoken claim each step must carry, what to leave off the board, a ten-minute budget with minute marks, a tested DiagramRun checklist that reports out-of-order steps, silent steps, code noise and overruns, and how to rehearse on the site's step-based whiteboard."
readingTime: "18 min"
---

A diagram in a design conversation is not a picture. It is a speech with a visual aid. Two candidates can draw nearly identical boxes, and one is understood while the other is not, because the first said what each box was *for* at the moment it appeared and the second drew in silence and explained at the end, from memory, to someone who had already stopped following. The board is also a time-limited resource. Ten unplanned minutes spent on class boxes with every field listed is ten minutes not spent on the state diagram that would have exposed the bug.

This lesson drills a fixed sequence. It has eight steps, each with something to draw and one claim to say, and it takes ten minutes. It builds on the [walkthrough protocol](/java-lld/the-design-walkthrough-protocol/), which introduced the sequence, and on the diagram types in the [UML class lesson](/java-lld/uml-class-diagrams-and-relationships/) and the [sequence, state and package lesson](/java-lld/sequence-state-and-package-diagrams/). The mock timing lives in [the timed mock protocol](/java-lld/timed-mock-protocol-and-time-budgets/); this is its diagram-only cousin.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/whiteboard-diagrams-and-narration.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/whiteboard-diagrams-and-narration.svg" width="960" height="540" loading="lazy" alt="A ten minute strip with eight numbered steps in order, each showing what to draw and the claim to say, with minute marks 1, 3, 4, 5, 6, 8, 9 and 10. Below, three columns: keep on the board, leave to the code, and the checks a recording must pass." /></a>
  <figcaption>Figure 1. Eight steps in a fixed order, each with a spoken claim, finished by minute ten. The board holds structure and decisions, not code.</figcaption>
</figure>

## The eight steps

The order is the point. Each step adds the thing the next one needs, and the sequence mirrors the dependencies of the design: you cannot say who enforces an invariant before you have drawn the owner, and you cannot mark a race before there is a flow to mark. In code the steps are the constants of `DiagramStep`, declared in this order.

| # | `DiagramStep` | Draw | Say |
| --- | --- | --- | --- |
| 1 | `SCOPE_BOX` | Three to six requirements and the non-goals | "This is in; this is out; I will assume this." |
| 2 | `ENTITIES_AND_OWNERSHIP` | Entity and value boxes with "owns" edges | "This is the aggregate root because it enforces this invariant." |
| 3 | `INVARIANT_LIST` | The invariants, beside the boxes | "These must always hold; each is enforced here." |
| 4 | `STATE_DIAGRAM` | States and transitions for each lifecycle entity | "Illegal transitions fail like this." |
| 5 | `API_SIGNATURES` | At most eight signatures | "Callers get this result; failures look like this." |
| 6 | `MAIN_FLOW_SEQUENCE` | One sequence diagram of the main flow | "Walk through the happy path." |
| 7 | `CONCURRENCY_OVERLAY` | Marks on the sequence: shared state, guard, failure point | "Here two callers can interleave; this guard prevents it." |
| 8 | `TEST_LIST_AND_EXTENSIONS` | The tests and extension notes | "These tests prove the invariants; this extension changes that." |

Notice the structure of the claims. Step 2 ties ownership to an invariant. Step 3 ties each invariant to an enforcer. Step 4 names what failure looks like. Step 7 names a *guard*. Those are the rubric's critical dimensions, spoken at the moment they are drawn, which is why this sequence scores well when it is done in order and badly when it is shuffled. The [aggregates lesson](/java-lld/aggregates-and-ownership/), the [invariants lesson](/java-lld/invariants-and-illegal-states/) and the [state machines lesson](/java-lld/state-machines-and-legal-transitions/) are the background for steps 2 to 4.

## The claim is not optional

A step without a spoken claim is a drawing, and a drawing leaves the listener to guess the design. `DiagramRun.draw` takes the step, the minute, the claim and the labels that went on the board, and the first lines of the test's clean run show the pairing:

```java
new DiagramRun()
        .draw(DiagramStep.SCOPE_BOX, 1, "In: hold and confirm. Out: payments. Assume one venue.", "hold", "confirm")
        .draw(DiagramStep.ENTITIES_AND_OWNERSHIP, 3, "Show owns its seats because seat state must change together.", "Show", "Seat")
        .draw(DiagramStep.INVARIANT_LIST, 4, "One holder per seat, enforced in Show.", "I1: one holder")
```

A claim is one sentence in the shape of the table's third column: a decision plus its reason. "Show owns its seats because seat state must change together" passes. "Here is the Show class" does not say anything the box does not already say. A blank claim is reported by the checklist, and a claim that merely repeats a label is a problem you can hear in a recording even though the code cannot detect it.

## Ten minutes, with marks

The budget is `DiagramRun.BUDGET_MINUTES = 10`. Each step records the minute at which it was *finished*. The clean run in the test finishes its steps at minutes 1, 3, 4, 5, 6, 8, 9 and 10: scope in one minute, entities in two more, and then roughly a minute per remaining step. The lesson to take is the proportion. Scope, the state diagram and the concurrency overlay are small drawings that carry the heaviest ideas. The entity boxes are the one place the drawing can sprawl, so cap them. If you cannot explain an entity in the claim sentence, it is probably a detail for the code.

Minute marks must not go backwards. A mark that decreases means the recording was edited, the timer was reset, or a step was redrawn without being logged, and the checklist reports it.

## What goes on the board and what does not

Keep structure and decisions: boxes for the things with identity, "owns" edges, the invariants, states, signatures, the flow and the guard. Leave to the code: field types, getters, visibility modifiers, constructors, and any line you would write inside a method. The checklist enforces a crude but useful version of this. A label is flagged as code noise when it looks like a getter or setter call or contains a visibility keyword, and the message is `label belongs in code, not on the board: '…'`. The test draws a final step with the labels `getSeats()` and `private final Map` and expects exactly two such problems.

The reason is economy and attention. Every word on the board competes with the one claim you are making. A board that shows `private final Map<SeatId, Seat> seats` has answered a question nobody asked and has hidden the sentence "the Show owns its seats" in the noise.

## The checklist as code

`DiagramRun.problems()` is the checklist a reviewer applies to a recording, written so that it can be tested. It reports six kinds of problem.

| Problem | Example message | What it usually means |
| --- | --- | --- |
| Out of order | `ENTITIES_AND_OWNERSHIP drawn after API_SIGNATURES: out of order` | The design was drawn from the outside in; ownership will be an afterthought |
| Minutes going backwards | `minute marks go backwards at …` | The marks were not recorded as the drawing happened |
| Silent step | `ENTITIES_AND_OWNERSHIP drawn without a spoken claim` | A box was drawn without a decision behind it |
| Code noise | `label belongs in code, not on the board: 'getSeats()'` | The board is doing the code's job |
| Missing step | `missing step CONCURRENCY_OVERLAY` | The run skipped a step, often the overlay |
| Over budget | `finished at minute 11.5, budget is 10` | The drawing sprawled |

Two tests show the failure shape. A run that draws only two steps produces six problems, one `missing step` for each of the six it never drew. A run whose second step is the API, whose third step has a blank claim and whose last step finishes at minute 11.5 reports the out-of-order message, the silent-step message and the overrun at once. A clean run reports nothing, and `isClean()` returns true.

The checklist is deliberately small, and the limits matter. It cannot tell a *good* claim from a plausible one, it cannot see what is on the board beyond the labels you hand it, and its regular expression catches only the crudest noise. Use it as a floor. Passing it means the sequence was complete, ordered, spoken and on time. It does not mean the design was right.

## A failure trace: drawing from the outside in

A candidate begins with the method signatures, because they feel concrete.

1. **Minute 1.** Scope drawn, claim given. Fine.
2. **Minute 3.** `API_SIGNATURES` drawn before the entities. Out of order: the signatures use types that do not yet exist on the board.
3. **Minute 4.** The entity boxes appear with fields. The claim is blank, because they are "obvious". Silent step.
4. **Minute 5 to 9.** Invariants and states are drawn, and the flow follows. The invariants now describe what the signatures already promised, so ownership never became the reason for anything.
5. **Minute 11.5.** The tests are listed. Over budget, and there is no overlay, so nobody ever said where two callers could interleave.

The recording is the same as a design that happens to be right, until someone asks "who stops two bookings of one seat?" The sequence exists to make the answer appear on the board before the question is asked. The fix is not to draw faster. It is to draw in order and to treat the claim as part of the drawing.

## Edge cases and trade-offs

- **A step that does not apply.** A stateless component has no state diagram. Draw the step anyway, with one box, and say the claim: "This has no lifecycle; every call is independent, so there is nothing to protect". Skipping it silently looks the same as forgetting it.
- **Two lifecycles.** Draw the more important one in full and name the other in a line. The ten minutes do not stretch.
- **A flow with a branch.** Draw the happy path only. Branches belong in the state diagram and the failure contract.
- **A shared-nothing design.** Step 7 still has a claim: "No two callers share this state; each request owns its data". That sentence is a design decision, and saying it is credit.

| Decision | Chosen here | Alternative | Deciding fact |
| --- | --- | --- | --- |
| Order | Fixed, inside out | Whatever feels natural | Ownership must precede invariants, invariants must precede signatures |
| Words on the board | Structure and decisions | Everything, including types | Attention is the limited resource |
| Where the claim lives | Said aloud, one sentence per step | Written on the board | Speaking is quicker and a recording keeps it |
| How strict the checklist is | A floor that can be tested | A holistic judgement | A floor is repeatable; judgement still follows it |

## Rehearsing on the site's whiteboard

The [whiteboard](/whiteboard/) keeps a board as an ordered sequence of steps, each with a title and an explanation. This maps onto the lesson directly: one page per `DiagramStep`, the page title the step name, and the page's explanation field holding the one-sentence claim. A board supports up to 12 steps, 2,000 elements per step and 2 MB of stored page data, so eight pages fit with room to spare. Each step is a native Excalidraw scene, not a screenshot, and the board can be exported as `.engg-board.json`, a single step as an Excalidraw file, or the current step as an SVG. The [board format page](/whiteboard/format/) specifies the JSON, including the `pages` list with `id`, `title`, `explanation` and `scene`.[^board]

Two cautions. The whiteboard is a rehearsal tool and its explanation field is not a substitute for saying the claim aloud on a recording, because the exercise below is about narration. And the board format page warns that an exported file is only as good as its review: if you ask a program to draft a board, check the drawing and its explanations yourself before trusting them.

## Exercise: two diagram-only runs

Choose one case studio you have already read and, on separate days, run it twice from a blank board, drawing and narrating only. Use the [rate limiter](/java-lld/case-rate-limiter/) or the [job scheduler](/java-lld/case-job-scheduler/); do not use a held-out prompt, which is reserved for the [readiness gate](/java-lld/readiness-gates-and-the-senior-principal-bar/).

Acceptance criteria:

- Each run has eight steps in `DiagramStep` order, finishing within ten minutes on a timer, and is recorded with audio.
- For every step, a note of the minute it finished and the one-sentence claim you said, taken from the recording and not from memory.
- Step 3 lists at least three invariants, each with an enforcer named on the board.
- Step 7 names the shared state, the guard and one failure point of the main flow.
- No board label that looks like a getter, a visibility keyword or a field type.
- The notes replayed through `DiagramRun.draw`, in a scratch test or by hand against the table above, with an empty problem list. If it is not empty, list each problem and what you will change in the second run.
- The second run is faster in the entity step and unchanged in the claim step. Write one sentence on what moved.

<details class="knowledge-check">
<summary>Why is the concurrency overlay drawn on the sequence diagram instead of on the entity boxes, and what in a recording tells you it was done well?</summary>

A race is a property of a flow over time, not of a box. Entity boxes show what exists. The sequence shows which caller touches which state in which order, and the overlay marks the places where two sequences could interleave, so the guard can be attached to a specific place. Drawing it on the boxes invites a vague "this class is thread-safe". In a recording, three things show it was done well: the shared state is named, the guard is named and tied to a particular step of the flow, and one failure point is said aloud with what happens there. The checklist can confirm only that a step with the overlay's name exists, in order, with a non-blank claim; whether the claim identifies a real interleaving is for the listener.

</details>

**Takeaway:** draw eight things in a fixed order and say one decision-bearing sentence with each, in ten minutes. Keep structure and decisions on the board and code in the code. Check a recording for order, silence, noise, missing steps and overrun, and remember that a clean checklist is the floor, not the grade.

Evidence: source in [DiagramStep.java](/examples/java-lld/src/main/java/lld/m14/whiteboarddiagramsandnarration/DiagramStep.java) and [DiagramRun.java](/examples/java-lld/src/main/java/lld/m14/whiteboarddiagramsandnarration/DiagramRun.java); tests in [WhiteboardDiagramsAndNarrationTest.java](/examples/java-lld/src/test/java/lld/m14/whiteboarddiagramsandnarration/WhiteboardDiagramsAndNarrationTest.java). Run `mvn -Dtest='lld.m14.whiteboarddiagramsandnarration.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 (Java 21, no preview features) with JUnit Jupiter 6.1.3: 4 invocations, 0 failures. The whiteboard facts were read from the site's own `/whiteboard/` and `/whiteboard/format/` pages; I did not run the browser tool. This is the author's own run, not an independent review.

## References

[^board]: engg-md, [Whiteboard](/whiteboard/) and [Board format and agent workflow](/whiteboard/format/): a board is an ordered sequence of steps with explanations, each step a native Excalidraw scene and not a screenshot; "Export board" downloads `.engg-board.json`, "Export step" a native `.excalidraw` file and "Export SVG" a portable image of the current step; the version 1 format has `format: "engg-md-board"`, `version`, `title` and `pages` with `id`, `title`, `explanation` and `scene`; limits are 12 steps, 2,000 elements per step and 2 MB of stored page data.
