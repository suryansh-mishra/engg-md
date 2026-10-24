---
title: "Seen-item filtering and feedback"
subtitle: "Hiding what a user has already seen is a memory-versus-recall trade-off, and the feedback it produces is biased by what the system chose to show."
description: "Exact seen sets versus Bloom filters with false-positive recall cost, when to mark an item seen, retention and privacy limits, event idempotence, and how position and selection bias distort offline evaluation of recommendations."
readingTime: "10 min"
---

A feed that shows the same item twice feels broken. A seen-item filter prevents that by removing items the user has already been shown. It sounds like a set lookup, and it is, but the set is huge, "seen" has more than one meaning, and the data collected about what users do afterward only describes what the system chose to show.

## An exact set or a Bloom filter

An exact per-user set of item IDs is simple and has no errors. Suppose, with invented numbers, 1 million users each keep 1,000 seen IDs of 8 bytes. That is 8 GB of raw IDs, before any index overhead. A Bloom filter at 10 bits per key needs 1,000 × 10 bits = 1,250 bytes per user, 1.25 GB in total. The earlier lesson [Bloom filters and false positives](/system/learn/bloom-filters-and-false-positives/) shows 10 bits per key with 7 hash functions gives roughly 1%.

The error direction suits this job. In a correctly built filter that still holds the item, a lookup never says "absent" for an inserted ID, so within that retained state there are no false negatives. That does not mean a seen item can never repeat: an item that has rotated out of the window, a seen-write that was lost or has not landed, or a filter that was reset can all show it again.

A false positive makes the filter say "seen" for an item the user has not seen, and the item is wrongly hidden. The false-positive rate `p` is P(filter says present | item absent), and for a filter with m bits, k hashes, and n inserted items it is about (1 − e^(−kn/m))^k. It is not the share of "seen" answers that are wrong, which also depends on how many candidates really were seen. With 19 unseen candidates and 1 seen one at p = 1%, you expect 0.19 false positives against 1 true positive, so about 16% of "seen" answers are wrong. The Redis documentation's phrase "one out of every N positive answers will be wrong" is shorthand for the rate and is not the conditional definition.[^redisbf]

That hidden item is a recall cost. With 6 unseen candidates per request and p = 1%, the expected number wrongly dropped is 6 × 0.01 = 0.06 per request, and 0.6 at 10% (arithmetic with independent errors). Over-fetch candidates so a few drops do not leave an empty slot, or loop to the next candidate, as Redis's ad-placement example does.[^redisbf]

A standard Bloom filter has a fixed bit array that does not grow with insertions. Insert more than it was sized for and it saturates: with 10,000 bits and 7 hashes, 1,000 items give p ≈ 0.8%, 2,000 give 13.8%, and 5,000 give 80.7% (computed from the formula above). Scalable filters add new, larger sub-filters as the first fills, and Redis exposes capacity and expansion options for this.[^redisbf] A filter also cannot delete one key. So rotate time-windowed filters, such as a current and a previous window, and check both. A lookup is positive if either window says so. If the two windows' false-positive events are independent, the combined rate is 1 − (1 − p)², so two windows at 1% each give 1.99%. Windows that share hash functions or overlap in content can be correlated, and the safe bound is the union bound, at most p₁ + p₂ = 2%. Expected drops are linear and need no independence: 6 unseen candidates lose at most 6 × 0.02 = 0.12 on average. Items older than the windows can reappear, which is a deliberate product rule: the window is the retention policy.

## What "seen" means

| Mark seen when... | Benefit | Cost |
|---|---|---|
| The response is built (serve time) | Synchronous and simple | Hides items the user never scrolled to |
| The client reports a render or dwell | Matches what the user saw | Reports are delayed, so repeats can appear in between |

A client that records many events and sends them in a batch, as in the book's mobile location example, delays them by definition.[^xu11] A common mitigation is a short-lived per-session set of served IDs, in addition to the durable record. Another failure is the asynchronous seen-write that lands after the next page request was built, so two quick page loads show duplicates even though nothing is broken in the filter. Writing the served IDs before returning the response shortens that gap but does not close it. Two concurrent requests for the same user can both read "unseen" before either one writes. To avoid duplicates, make the check and the reservation one atomic step (for example, a per-user atomic add that returns whether the ID was new), or serialize requests per user or session. Otherwise accept a small, measured duplicate rate.

Seen events are delivered at least once. Adding an ID to a set or Bloom filter twice changes nothing, so that update is idempotent. An impression counter is not, and needs a stable event ID to deduplicate, as covered in [Idempotent consumers](/system/learn/idempotent-consumers/).

## Retention and privacy

A seen list is behavioral data. A Bloom filter does not anonymize it: anyone holding a user's filter can test whether a known item ID is in it, and the filter is still keyed to the user. Deleting one user's history means deleting or rebuilding their filter, since single items cannot be removed. If the durable impression log is the source of truth, the filter is a rebuildable cache, much like the replaceable location cache in the book's nearby-friends design.[^xu12] Retention periods, deletion requests, and privacy obligations are the subject of a later lesson on retention, deletion, and privacy.

## Feedback is biased by exposure

<figure class="lesson-figure" tabindex="0"><a href="/images/lessons/geo/feedback-loop.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/lessons/geo/feedback-loop.svg" width="960" height="540" loading="lazy" alt="A loop: candidates, seen filter, ranker, shown items, user feedback, event log, training and evaluation back to the ranker, and a seen store feeding the seen filter." /></a><figcaption>The log records only what was shown. The seen filter and the ranker both shape it.</figcaption></figure>

Users click only on what they are shown, so the logged data is not a random sample of preferences. Schnabel and colleagues treat this as a selection-bias problem and use inverse propensity scoring (IPS) from causal inference. It gives unbiased performance estimates when the propensities (the probabilities of observing each item) are known, at the price of higher variance.[^schn] Known propensities are not enough alone. Every eligible item the target policy might show needs a positive probability of having been shown, and the observation or examination model has to be right. An item with zero exposure cannot be recovered by weighting, and "not shown" is not negative feedback. Joachims and colleagues apply the same idea to position bias with an examination model, where a click requires the user to examine a result first, and estimate propensities with randomized interventions.[^joa]

An invented example: items A and B each have a 10% chance of a click if examined. A sits at rank 1, examined with probability 0.5. B sits at rank 5, examined with probability 0.1. Expected click rates are 5% and 1%, so a naive comparison calls A five times better. Dividing each click by its examination probability gives 10% for both. In a 2,000,000-impression simulation of this setup, the naive rates were 4.98% and 1.02%, and the weighted ones 9.97% and 10.18%. The extra spread on B comes from its weight of 10, and clipping small propensities trades bias for variance.[^joa]

Three evaluation habits follow:

- **Split by time.** Covington and colleagues report that predicting a future watch performed better in live tests than predicting a randomly held-out watch, which can use events that happened after it as input. A time-ordered split mirrors how the model is used.[^cov2]
- **Do not trust offline metrics alone.** The same paper notes that live A/B results are not always correlated with offline experiments.[^cov2] See [Relevance signals and evaluation](/system/learn/relevance-signals-and-evaluation/).
- **Keep an exploration slice, with limits.** Randomize a small share of slots among items that are authorized and eligible for the user, never among blocked, unsafe, or already-seen items, and log the propensity at serving time, along with the policy version. Propensities generally cannot be inferred reliably from a log of only shown items. They can be rebuilt later only if the versioned policy, its inputs, and the full candidate data were kept.

The seen filter adds to this: a filtered-out item has zero exposure, so a ranker trained on the log never learns about it, and a hidden false positive looks like a lack of interest.

<details class="knowledge-check">
<summary>Knowledge check: a filter at 10 bits per key has a 1% false-positive rate. Why is that acceptable for seen-item filtering but not for a security allow-list?</summary>

For seen items, an error hides one unseen item, a small recall loss that over-fetching can absorb, and a retained seen item is not repeated. For an allow-list, a false positive grants access that should not exist. The cost of the error direction decides, not the percentage alone.

</details>

**Takeaway:** A seen filter trades memory for a small recall loss and needs a clear rule for when an item counts as seen and how long that lasts. Whatever it and the ranker choose to show shapes the feedback, so evaluate with time splits, logged propensities with positive exposure for eligible items, and live tests.

## References

[^redisbf]: Redis, ["Bloom filter"](https://redis.io/docs/latest/develop/data-types/probabilistic/bloom-filter/), probabilistic data types. A negative answer is certain, "one out of every N positive answers will be wrong" (its shorthand), the "has the user already seen this ad" example that retries until a non-member is found, and `BF.RESERVE` with error rate, capacity, expansion, and non-scaling options. The storage, saturation, expected-drop, base-rate, and combined-window figures here are the lesson's own arithmetic on invented numbers.
[^xu11]: Xu, A. and Lam, S., *System Design Interview – An Insider's Guide (Volume 2)*, ByteByteGo imprint / © Byte Code LLC, 2022, Ch. 3 "Google Maps", printed p. 70 (PDF p. 78). Client buffering with batched sends every 15 s. Used only as an analogy for delayed client reports.
[^xu12]: Same book, Ch. 2 "Nearby Friends", printed p. 45 (PDF p. 53). A replaceable cache refilled by new updates, with history kept elsewhere. Used only as an analogy.
[^schn]: Schnabel, T., Swaminathan, A., Singh, A., Chandak, N., and Joachims, T., ["Recommendations as Treatments: Debiasing Learning and Evaluation"](https://arxiv.org/abs/1602.05352), ICML 2016, §1 and §3. Selection bias, IPS unbiased estimators given propensities, and the variability cost.
[^joa]: Joachims, T., Swaminathan, A., and Schnabel, T., ["Unbiased Learning-to-Rank with Biased Feedback"](https://arxiv.org/abs/1608.04468), WSDM 2017, §4 to §5 and §7. Examination model, propensity-weighted learning, propensities from randomized interventions, and propensity clipping. The A/B example and its simulation are the lesson's own, on invented rates.
[^cov2]: Covington, P., Adams, J., and Sargin, E., ["Deep Neural Networks for YouTube Recommendations"](https://doi.org/10.1145/2959100.2959190), RecSys '16, §2 (live A/B results not always correlated with offline experiments) and the label and context selection discussion with Figure 5 (predicting a future watch performed better in A/B testing).
