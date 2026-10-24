---
title: "Count-min sketch and heavy hitters"
subtitle: "Estimate how often any key occurred in a few kilobytes, and know why that alone does not tell you which keys are the biggest."
description: "Use a count-min sketch for per-key frequency estimates with a one-sided error bound, read its epsilon, delta, and total-count guarantee correctly, and pair it with a candidate set to find heavy hitters."
readingTime: "9 min"
---

Which URLs get the most requests? A map from URL to count is exact, but it grows with the number of distinct URLs, which can be huge. A count-min sketch keeps approximate counts in fixed memory.

## The structure

A **count-min sketch** is a grid of counters with `d` rows and `w` columns, and each row has its own hash function.

- **Update** `(key, c)`: in every row `j`, add `c` to the cell `h_j(key)`.
- **Query** `key`: read the cell `h_j(key)` in every row and return the **minimum**.

Different keys collide in a cell and add to each other's counts. When every current count is non-negative, a cell holds the key's own count plus the counts of colliding keys, so it is never below the truth, and the minimum picks the least-polluted row.[^cm1] The error is one-sided: the estimate is at least the true count.

## What the guarantee says

The paper's non-negative case is a statement about the vector of **current** counts `a`: every `a_i ≥ 0` at the time you query. It does not require that the stream only inserts. The paper's turnstile model allows updates `c` of either sign, and the non-negative case is the turnstile case where the application guarantees that no count goes below zero.[^cm2] Each cell is then the sum of the current, non-negative counts of the keys that hash to it. The paper chooses `w = ⌈e/ε⌉` and `d = ⌈ln(1/δ)⌉` and proves for that case that the estimate `â` of a key's true count `a` satisfies `a ≤ â`, and, with probability at least `1 − δ`, `â ≤ a + ε·N`, where `N = ‖a‖₁` is the sum of the current counts.[^cm1]

Insert-only is therefore sufficient but not necessary. A delete that leaves every count at zero or above keeps the guarantee, and `N` shrinks with the deletion. For one key, ten inserts of 1 and five deletes of 1 give a current count of 5, while the sum of the absolute updates is 15; `N` uses the current counts. In an insert-only stream the two coincide.

Read each symbol carefully:

| Symbol | Meaning | Example |
| --- | --- | --- |
| `ε` | Error as a fraction of `N`, not of one key's count | 0.01 |
| `δ` | Chance that one query exceeds the bound | 0.01 |
| `N` | Sum of the current counts, `‖a‖₁` (for a general vector, the sum of current absolute values), not the sum of all signed updates | 200,000 |
| `w`, `d` | Columns and rows | 272 and 5 |

With those numbers the bound is `ε·N = 2,000`, in 272 × 5 = 1,360 counters. The arithmetic checks: `⌈e/0.01⌉ = 272`, `⌈ln 100⌉ = 5`, and `e^-5 ≈ 0.0067`, below 0.01.

Four consequences:

- **The bound is per query.** The `1 − δ` applies to one chosen key. It does not promise that every query is inside the bound at once.
- **The error is absolute.** A key with a true count of 50 may read as high as 2,050 under this bound. The sketch is useful for large counts and weak for small ones. In a skewed illustrative test (200,000 events over 5,000 keys), no key was underestimated, none exceeded the bound, and the largest overestimate was 677. The top key's true count of 31,462 was read as 31,597.
- **Deletions that stay non-negative are fine.** In a second illustrative test, 150,000 inserts over 2,000 keys were followed by deleting 40% of each key's count, so every count stayed at or above zero. The sum of current counts was 90,817, and the sum of absolute updates was 209,183. Across 20 runs and 40,000 queries with `ε = δ = 0.01`, no key was underestimated and none exceeded `ε·N` for the current `N` (the largest overestimate was 417, against `ε·N` of about 908).
- **A count that goes negative breaks the minimum.** If any component can become negative (the paper's general case), a cell can add a negative count to a positive one and fall below the truth. A tiny example: with one column, `+100` for key A and `−150` for key C leaves the cell at `−50`, below A's true count of 100. With the full 272 × 5 grid, the minimum for A was below 100 in 5 of 200 runs of a similar test. For this case the paper uses the median of the rows instead, with a two-sided error of at most `3ε‖a‖₁` and a different probability statement, 1 − 1/4 in Theorem 2.[^cm2] So a negative update by itself does not break one-sidedness; a negative **current count** does.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/count-min-sketch-and-heavy-hitters.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/count-min-sketch-and-heavy-hitters.svg" width="960" height="540" loading="lazy" alt="A grid of counters with three rows and eight columns. A key hashes to one cell in each row. The cells hold 9, 4, and 7 because other keys collide, and the query returns the minimum, 4. A separate small box holds candidate keys that are checked against a threshold, since the sketch cannot list keys." />
  </a>
  <figcaption>Each row hashes the key to one cell. The query takes the smallest of those cells. A separate candidate set names the keys.</figcaption>
</figure>

## Heavy hitters need a candidate set

A **heavy hitter** is a key whose count is at least a fraction `φ` of the total.[^cm3] The sketch can answer "how many for this key?" but it stores no keys, so it cannot answer "which keys are big?" Hash cells are shared and cannot be reversed to names.

The paper's approach for insert-only (cash-register) streams keeps the sketch and a small heap of candidates. When an update arrives, it queries the key's estimate and, if the estimate is above `φ·N` for the current `N`, adds the key to the heap, then drops heap entries that fall below the threshold. At the end, keys still above `φ·N` are output. Because estimates never undercount, every true heavy hitter is included, and with probability `1 − δ` no key with a true count below `(φ − ε)·N` is returned.[^cm3] So some keys slightly under the threshold can appear. This heap procedure stays insert-only. With deletions the paper uses a different, hierarchical method for the turnstile case.[^cm3]

A different tool, the Frequent Items sketch, keeps candidate keys itself and returns approximate counts for the heavy hitters, for integer weights.[^ds1] The choice depends on whether you need arbitrary point queries (count-min) or the top list (a heap, or Frequent Items).

## Operating it

- **Merge** two sketches by adding cells, which works only if they use the same dimensions and hash functions. This follows from the update rule and is not a quoted guarantee.
- **Hot keys** also overload partitions, a separate problem from estimating them. See [Partition keys and hot spots](/system/learn/partition-keys-and-hot-spots/).
- **State the setting.** Record `ε`, `δ`, the hash seeds, whether counts can go negative, and what `N` means in your pipeline, for example the current sum per window or since start.

<details class="knowledge-check">
<summary>Knowledge check: a sketch with ε = 0.001 has current counts that sum to N = 10,000,000, and no count is negative. A key reads 4,000. What can you say about its true count, and can you use the sketch to list the top 10 keys?</summary>

With every current count at or above zero, the estimate never undercounts, so the true count is at most 4,000. If counts could go negative, even that would not hold. Here `N` is the current sum of counts, and the error allowance is 0.001 × 10,000,000 = 10,000, larger than the reading itself, so the true count could be anywhere from 0 to 4,000. The sketch cannot list top keys. You need a candidate set such as a heap of keys (insert-only), or a Frequent Items sketch.

</details>

**Takeaway:** a count-min sketch never undercounts while every current count is non-negative, and then overcounts by at most `ε·N` with probability `1 − δ` per query, where `N` is the sum of current counts. Deletions are fine until a count would go negative. It answers questions about keys you name. To find heavy hitters, add a candidate set.

## References

[^cm1]: Graham Cormode and S. Muthukrishnan, "An improved data stream summary: the count-min sketch and its applications," Journal of Algorithms 55(1):58-75, 2005. Read from the author-hosted full-paper PDF, [cm-full.pdf](https://www.cs.ox.ac.uk/people/graham.cormode/pubs/papers/cm-full.pdf) (18 pages; in that copy the printed page numbers match the PDF page numbers and may differ from the journal's pagination), linked from the author's [publication page](https://www.cs.ox.ac.uk/people/graham.cormode/pubs/html/CormodeMuthukrishnan04CMJalg.html), read 23 Oct 2026. Sketch structure and parameters `w = ⌈e/ε⌉`, `d = ⌈ln(1/δ)⌉` with pairwise-independent hashes, p. 6; point-query estimate as the row minimum, and Theorem 1 (non-negative case: `a ≤ â`, and `â ≤ a + ε‖a‖₁` with probability at least `1 − δ`), p. 7, whose proof uses that all `a_i` are non-negative in this case. That a cell depends only on the current vector, so that deletions are allowed while every current count is non-negative, follows from the update rule on p. 4 and the proof on p. 7; the lesson states it as its reading. The numerical examples are the lesson's own simulations (standard library and numpy).
[^cm2]: Cormode and Muthukrishnan (2005), [cm-full.pdf](https://www.cs.ox.ac.uk/people/graham.cormode/pubs/papers/cm-full.pdf), p. 4 (Section 2, the update model `a_i(t) = a_i(t−1) + c_t`; cash-register means `c_t` is positive, turnstile allows negative `c_t`, with the "general case" where counts may become negative and the "non-negative case" where the application guarantees they do not) and p. 8 (the median estimator and Theorem 2: with probability `1 − 1/4`, `a_i − 3ε‖a‖₁ ≤ â_i ≤ a_i + 3ε‖a‖₁`). The claim that the minimum can underestimate when a count is negative is the lesson's inference, shown by the one-column example and the simulation above.
[^cm3]: Cormode and Muthukrishnan (2005), [cm-full.pdf](https://www.cs.ox.ac.uk/people/graham.cormode/pubs/papers/cm-full.pdf), p. 5 (definition of φ-heavy hitters as items with `a_i ≥ φ‖a‖₁`), p. 12 (Section 5.2 "Heavy Hitters": the heap-based procedure and Theorem 6 for the cash-register, inserts-only case) and p. 13 (the turnstile case, using hierarchical sketches and a search over them).
[^ds1]: Apache DataSketches documentation, ["Frequency Sketches"](https://datasketches.apache.org/docs/Frequency/FrequencySketches.html). Frequent Items sketches are heavy-hitters algorithms that return approximate counts for items, with integer weights.
