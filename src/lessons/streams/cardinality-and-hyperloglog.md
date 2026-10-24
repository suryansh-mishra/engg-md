---
title: "Cardinality and HyperLogLog"
subtitle: "Count distinct things in kilobytes by keeping only the rarest hash pattern seen in each of many small buckets."
description: "Estimate the number of distinct entities in a stream with HyperLogLog, including the hash assumption, the standard-error arithmetic, mergeability, and what the estimate cannot tell you."
readingTime: "8 min"
---

How many different users opened the app today? Counting events is one add per event. Counting distinct users seems to need a remembered set of every user ID, and that set grows with the answer.

## The exact answer is big

An exact distinct count stores each distinct value, so memory grows with the number of distinct values. With a hundred million users that is gigabytes per counter, and you may want a counter per page, per day, per region. A **cardinality sketch** trades a small, known-in-advance error for a fixed, small memory size.

## The idea: rare patterns imply many items

Hash each item to a string of bits that behaves like uniform random bits. Half of hashes start with a `1`, a quarter with `01`, and so on. If you see a hash with `ρ - 1` leading zeros before the first `1`, such a pattern appears about once per `2^ρ` distinct items, so the largest ρ seen hints at the cardinality.

One maximum is too noisy. HyperLogLog splits the stream into `m = 2^p` registers: the first `p` bits of the hash choose a register, and the rest give a ρ value, of which each register keeps only the maximum. The estimate combines the registers with a harmonic mean, so one lucky register does not dominate.[^hll1]

An illustrative case with `p = 2`, so `m = 4` registers and 8-bit hashes:

| Item | Hash bits | Register | Remaining bits | ρ |
| --- | --- | --- | --- | --- |
| `u1` | `10 001011` | 2 | `001011` | 3 |
| `u2` | `10 000110` | 2 | `000110` | 4 |
| `u1` again | `10 001011` | 2 | `001011` | 3, already covered |

Register 2 now holds 4. Seeing `u1` again changes nothing, which is why repeats do not inflate the count.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/cardinality-and-hyperloglog.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/cardinality-and-hyperloglog.svg" width="960" height="540" loading="lazy" alt="An item is hashed to bits. The first bits select one of four registers and the remaining bits give a leading-zero count that the register keeps if it is the largest seen. Two sketches built on separate partitions are merged by taking the larger value in each register." />
  </a>
  <figcaption>A register keeps only the largest ρ it has seen. Merging two sketches takes the larger value per register.</figcaption>
</figure>

## How accurate

The original paper reports a typical relative error, the standard error, of about `1.04 / √m`, and describes estimating cardinalities beyond a billion to about 2% with 1.5 kilobytes.[^hll2] These numbers follow from the table:

| Registers `m` | `1.04 / √m` |
| --- | --- |
| 1,024 | 3.25% |
| 2,048 | 2.3% |
| 16,384 | 0.81% |

A simulation with `m = 1,024` and 50,000 distinct items over 60 runs gave a root-mean-square error of 3.35%, close to the 3.25% figure. That check used a simple implementation written for this lesson, so it shows the arithmetic and does not validate a library.

State the error as a standard error, not a hard limit. Apache DataSketches notes that its HLL error is not Gaussian and its bounds are not hard limits. It documents a relative standard error of 0.0065 at `lgK = 14`, so quote the constant for the exact implementation you use, since estimators differ.[^ds1]

## Assumptions that must be stated

- **A good hash.** The analysis assumes hashed values act like independent uniform bits. A poor or inconsistent hash breaks the error claim.[^hll3] DataSketches hashes inputs into 128-bit values.[^ds1]
- **The same hash and settings to merge.** Sketches built on partitions combine by taking the larger value per register, which equals the sketch of the union.[^hll4] A check confirmed identical registers for a merged sketch and a single sketch over the union. Merge only sketches made with the same hash function and configuration.
- **Entities, not events.** The sketch counts distinct hashed inputs. In a check with 500,000 raw events from 50,000 users, the estimate was 50,635, about the user count. If you hash `session_id`, you count sessions. Decide the entity before choosing the key.
- **Unions, not intersections.** DataSketches does not recommend HLL for set intersection or difference, and suggests Theta sketches for them. HLL cannot be merged with Theta sketches.[^ds1]
- **Not additive over time.** Seven daily distinct counts do not add up to the weekly distinct count, because one person can appear on several days. Keep one sketch per day and merge the seven.

A sketch also cannot list who was counted or remove a user. For windows over event time, see [Event time, windows, and late data](/system/learn/event-time-windows-and-late-data/).

<details class="knowledge-check">
<summary>Knowledge check: a dashboard shows 12,000 daily unique visitors with `m = 4,096`, and the weekly total adds the seven daily numbers. Why is the weekly number wrong, and what is the typical error of one daily number?</summary>

People who visit on more than one day are counted once per day, so the sum overcounts. Merge the seven daily sketches, which needs the same hash and size, then read the estimate. For one daily number, `1.04 / √4096` is about 1.6%, a typical error and not a guaranteed limit.

</details>

**Takeaway:** HyperLogLog estimates distinct entities in fixed memory with a typical relative error of about `1.04 / √m`, assuming a good hash. Merge sketches with the same hash and configuration, do not add distinct counts, and do not use it to count raw events or to enumerate members.

## References

[^hll1]: Philippe Flajolet, Éric Fusy, Olivier Gandouet, and Frédéric Meunier, ["HyperLogLog: the analysis of a near-optimal cardinality estimation algorithm"](https://algo.inria.fr/flajolet/Publications/FlFuGaMe07.pdf), 2007 Conference on Analysis of Algorithms (AofA 07), DMTCS proc. AH, pp. 127-146, algorithm in Fig. 2 on p. 130 (the leftmost-1 position ρ, registers addressed by the first bits, harmonic-mean indicator). Hash values are split across registers, each keeping a maximum observable; the estimate combines them. The `p = 2` walkthrough is the lesson's own illustration.
[^hll2]: Flajolet et al. (2007), abstract, p. 127 and Theorem 1, p. 131. Standard error is "typically about 1.04/√m," cardinalities beyond 10^9 with typical accuracy 2% using 1.5 kilobytes; Theorem 1 gives a standard error of β_m/√m under the ideal-multiset model, with β_128 about 1.046 and a limit of about 1.039. The percentages in the table are the lesson's arithmetic.
[^ds1]: Apache DataSketches documentation, ["HyperLogLog Sketches"](https://datasketches.apache.org/docs/HLL/HllSketches.html). `lgK` from 4 to 21; inputs hashed to 128-bit values; at `lgK = 14` the relative standard error is 0.0065 (0.8326/√K); error is not Gaussian and bounds are not hard limits; not recommended for set intersection or difference; cannot be merged with Theta sketches.
[^hll3]: Flajolet et al. (2007), p. 128, and Definition 1, p. 131. Hashed values are assumed to resemble uniform, independent bits, modeled as an "ideal multiset"; the paper notes a 32-bit hash suffices to estimate cardinalities above 10^9 in practice.
[^hll4]: Flajolet et al. (2007), footnote 4, p. 143. For an arbitrary partitioning into subfiles, collect register values and apply a componentwise max. The 500,000-event and merge checks were run in a short script of the lesson author's own, with the hash `blake2b` truncated to 64 bits.
