---
title: "Design a recommendation service"
subtitle: "A recommender narrows a large catalog in stages, and the hard parts are what the logs record, what the model may know, and what the filters suppress."
description: "A bounded recommendation service design: candidate generation then ranking, separate decision and client-exposure events, features as of what was available at decision time, fallback and selection bias, a seen-item table versus a Bloom filter with conditional false suppression, atomic reservation for hard no-repeat, and deletion from immutable logs."
readingTime: "13 min"
---

A recommendation service answers one question many times: which twenty items, out of millions, should this user see now? The model gets the attention, but most of the correctness work sits around it. Logs decide what the model can learn, time decides what it may know, and filters decide what is silently removed.

## Scope and invariants

Assume a signed-in home page that shows 20 items from a large catalog, built per request from precomputed candidate sources and an online ranker. Exploration algorithms, ad auctions, and model architecture are out of scope, and no accuracy figure appears in this lesson: any number would depend on your data.

Invariants:

1. **Stages narrow the set.** A cheap stage proposes a few hundred items; a richer stage orders them.
2. **Decisions and exposures are different facts.** The server logs what it *offered*; the client logs what was actually *visible*. Nothing is called "shown" because the server sent it.
3. **No leakage.** A training example uses only values that were *available* when the decision was made, and is evaluated on a later period.
4. **Eligibility is rechecked at serve time** against the catalog, because candidate lists are stale.
5. **The no-repeat promise is named.** Either it is best-effort, or a reservation makes it hard; the design never implies the second while building the first.
6. **User data has a retention limit and a deletion path,** and the design says what that does and does not undo.

| Access | Pattern | Note |
|---|---|---|
| Serve | generate, filter, rank, recheck, log the decision | online, latency-bounded |
| Exposure | client appends visibility events with a stable ID | at-least-once, so dedupe |
| Train | read logs and features as of each decision | offline, time-split |
| Delete user data | registry entry, then purge or erase each store | must reach every store |

## Minimal topology

A request goes to the recommendation API. It collects candidates from a few sources, removes what the user has already seen, scores the rest with a ranker, rechecks eligibility against the catalog, and returns the page. It writes one **decision record** to a log. The client reports **exposure events** when an item meets the visibility rule. Offline jobs build candidate tables and train the ranker from both logs.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/design-connected-recommendation-stages-and-logs.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/design-connected-recommendation-stages-and-logs.svg" width="960" height="540" loading="lazy" alt="A request flows through candidate sources, a seen-item filter, a ranker, and an eligibility recheck to a page of items. The server writes a decision log of what it offered, including model and fallback and feature versions. The client writes a separate exposure log when an item is visible. An offline job reads both logs with features as of availability time and a time split to train the next ranker." />
  </a>
  <figcaption>Figure 1. The serving path narrows candidates in stages. Two logs record two different facts: what the server offered, and what the client showed. Training reads both.</figcaption>
</figure>

## Candidates, then a ranker

Candidate generation must be cheap and broad, because it runs over the whole catalog; [Candidate generation, matching, and ranking](/system/learn/candidate-generation-matching-and-ranking/) covers the funnel in general. Typical sources are recent items in the user's segment, items that co-occur with the user's recent interactions, and nearest neighbors of a user embedding; the last is the subject of [Vector and hybrid retrieval](/system/learn/vector-and-hybrid-retrieval/). The ranker then scores a few hundred candidates with many more features. The YouTube paper describes this two-stage split: candidate generation narrows millions to hundreds with broad personalization, and ranking uses impression data and richer features to produce the final dozens. It also notes that ranking can combine candidate sources whose scores are not directly comparable.[^cov-stages] Treat those figures as that paper's example, not a target.

## Offered, responded, exposed

"Impression" hides three different facts, and training on the wrong one teaches the model the wrong thing.

| Event | Written by | Means | Does not mean |
|---|---|---|---|
| **Offer** (decision) | server | the ranker chose these items for this request | the user saw anything |
| **Response** | server or client | the page was delivered | any item was on screen |
| **Exposure** | client | an item met the visibility rule | the user read it |

The server writes one decision record per request, so a server that returns 20 items has *offered* 20, not shown 20. If the response failed, or the items were below the fold and never scrolled into view, no exposure exists. Make that explicit in the data: no exposure row means no claim that it was seen.

The decision record holds what you will need to audit or replay the decision: a `decision_id`; the pseudonymous user subject; for each offered item, its `position`; the `model_version` and a `fallback` flag; and the versions of the features and candidate sources used, so a later reader knows what the ranker saw. Keep only what you need and set a retention limit; see the deletion section.

The client writes an exposure event only when it meets a visibility rule that you define and document, for example "at least half the item is on screen for a minimum time." The number is a product decision, not a standard. The event ID is stable: `(decision_id, item_id, position)`. A client that retries an upload sends the same ID, and the log dedupes. A re-render is a policy choice too. A simple one is *one exposure per decision and item*; if you want to know about re-visits, log a separate counter. Say which, because "impressions" computed under the two policies differ.

Count **distinct users** for reach and exposures for the ranker's training rows. These are different numbers, and mixing them makes an item's popularity look larger than its audience. For a dashboard, an approximate distinct count is fine (see [Cardinality and HyperLogLog](/system/learn/cardinality-and-hyperloglog/)); for a frequency cap on one user and one item, count exactly.

The ranker trains on exposures with an outcome, because a click only means something relative to what was shown. The YouTube paper notes the ranker scores individual impressions, and prefers expected watch time over click-through because ranking by clicks can promote items users do not finish.[^cov-rank]

## Time, leakage, and selection bias

Features must be those that were *available* when the decision was made. A feature like "this item's clicks this week" computed after the week includes the very click you are trying to predict. The subtler trap is event time versus availability time. A click that happened at 10:00 but reached the feature pipeline at 10:20 was not available to a decision at 10:05. A point-in-time join on `event_time` would hand the model that click for a decision it could not have seen. Join on the time the value became available (ingest or publication time), or simply log the feature values the ranker actually used. Then split train and validation by time, not at random. The YouTube authors describe two related points: predicting a randomly held-out watch leaks future information, so they instead use only the user's actions *before* the label; and because a model trained on several weeks reflects the average over that window, they feed the age of the training example as a feature and set it to zero at serving.[^cov-time]

The logs are also shaped by the system that produced them: users can only react to what was shown. Schnabel and colleagues call such data missing not at random and apply causal-inference methods, built on propensity estimates, to correct for the selection bias in evaluation and training.[^schnabel] Practical consequences for this design:

- **A fallback label is not "no effect."** A page served in fallback order changes which items get exposure, and therefore what the system later learns. The `fallback` flag lets you exclude those rows from ranker training or analyze them separately. It does not make the remaining data unbiased.
- **Propensities need a real mechanism.** A propensity is the logged probability that an item was shown. It is meaningful where a random or known-probability exploration step actually chose the item, items outside exploration had some chance of being chosen, and your assumption about whether the user examined each position holds. Computing one from "candidate set plus position" and treating it as a correction is a claim about those assumptions, not a fact. If you do not randomize, do not pretend to have propensities.
- **Popular items dominate** both candidates and training data. Keep a freshness source so new items get exposure, and make any exploration share explicit and logged with its probability.
- **Log the candidate set size and position,** not only what was clicked, so later analysis can account for what the user could have chosen.
- **Offline metrics guide development,** but the YouTube authors rely on live A/B tests for the final decision because offline results do not always match.[^cov-rank]

## The seen-item filter: a table, a Bloom filter, or a reservation

The authoritative record is `seen(user_id, item_id, seen_at)`, written from **exposure events**, not from offers. If it were written at offer time, every item the user never scrolled to would vanish from their future pages.

Define the guarantee as a window: an item is "seen" if `seen_at >= now() - window`. The purge job deletes only rows already outside the window, so its timing never changes what the filter answers. Items older than the window may come back, and that is the stated behavior. Exposure events also arrive late, so a request that follows quickly can offer an item whose exposure has not landed yet. The seen table makes repeats *rare*; it does not make them impossible.

| | Exact set | Bloom filter |
|---|---|---|
| Memory | grows with history in the window | small |
| Wrongly shows a seen item | only through event lag | same lag, plus anything not added |
| Wrongly hides an unseen item | no | yes, at the filter's false-positive rate |
| Remove an item (undo, deletion) | easy | not in a standard filter; rebuild |

A Bloom filter has no false negatives for items that were added, but a "present" answer can be wrong.[^redis-bloom] Read the rate as a statement about **unseen** items: if the designed rate is 1%, about 1% of items the user has *not* seen get suppressed. It is not 1% of all recommendations. If 90% of a user's candidates are already seen, the filter wrongly hides about 0.1% of the candidates by that arithmetic, and a user with few unseen candidates still loses a visible fraction of the few they could have had.

The rate also holds only up to the capacity you configured. A fixed bit array keeps accepting inserts when it is full, and the error rate climbs. In a small model with a design of 1% at 1,000 items, the measured rate for unseen items was 1.0% at 1,000 inserted, 15% at 2,000, and 69% at 4,000.[^own] Redis's Bloom filter by default adds stacked sub-filters when the capacity is reached, which keeps the error near the configured rate at the cost of slower presence checks; with the `NONSCALING` option the error rate grows instead.[^redis-bloom] Neither removes an item. Rebuild from the exact table on a schedule so deletions and window expiry take effect. For a per-user window of a few hundred items, an exact set has no false suppressions at all. See [Bloom filters and false positives](/system/learn/bloom-filters-and-false-positives/), and [Seen-item filtering and feedback](/system/learn/seen-item-filtering-and-feedback/) for the general pattern.

**If "never repeat" must be hard,** a filter is not enough, because two concurrent requests for the same user can both read "unseen" and both offer the item. Use an atomic reservation: `INSERT INTO reserved (user_id, item_id, decision_id) ... ON CONFLICT DO NOTHING` at offer time, and drop any item whose insert returned no row. In a two-session test on PostgreSQL 16, the second insert waited for the first to finish and returned no row when the first committed, and returned a row when the first rolled back.[^own] The cost is that a response that fails after the reservation has burned the item, so release reservations when a response fails and decide how long an unexposed reservation lasts. If you do not need the guarantee, use the best-effort table and say so.

## Privacy and deletion

Events carry a user subject, so deletion must reach the decision log, the exposure log, derived feature tables, per-user candidate lists, reservations, and the seen filter. Immutable logs make "delete this user's rows" slow or impossible in place. Choose one mechanism for each log and write it down: a short retention period after which segments expire; tombstones or a **deletion registry** that readers and rebuild jobs respect; or per-user encryption keys that you destroy (crypto-erasure). See [Retention, deletion, and privacy](/system/learn/retention-deletion-and-privacy/) for the limits of each, including backups.

Every rebuild job, whether it recomputes features, regenerates candidate lists, retrains, or restores from backup, filters its input through the registry and a generation number, so a deleted user's data cannot return through a restore or a replay. A restore is followed by re-applying the registry before the data is served or trained on. A trained model may still carry influence from deleted data until it is retrained, so the policy should say when the next retrain happens; do not promise instant removal from a model. Applying the same rule as any per-user API (see [Authentication and authorization](/system/learn/authentication-and-authorization/)), the recommendation endpoint reads only the caller's own history.

## Worked trace, with a failure

Dana (`u9`) opens the home page. Her request gets `decision_id = d-77`. The exposure rule is "half the item on screen for one second," with one exposure per decision and item.

| Step | What happens | Result |
|---|---|---|
| 1 | Three sources return candidates; union and dedupe by item ID | a few hundred |
| 2 | Seen filter removes items with an exposure in the last 30 days | items from last week gone |
| 3 | Ranker misses its deadline | fallback: candidates in source order |
| 4 | Catalog recheck: `i-5` was deleted an hour ago | dropped; next candidate fills in |
| 5 | Decision record `d-77`: 20 offered items with positions, `fallback = true`, source and feature versions | 20 offers, 0 exposures so far |
| 6 | The response is delivered, but Dana scrolls past item 9 | exposures only for items 1 to 9 |
| 7 | The client retries its exposure upload | same IDs `(d-77, item, position)`, deduped |
| 8 | Dana scrolls back up; items 1 to 3 render again | no new exposures under the one-per-decision policy |
| 9 | Dana's next request comes before the exposures for step 6 land | items 4 to 9 can be offered again: the table is best-effort |
| 10 | Nightly training joins on the time features became available, and splits by day | `fallback = true` rows excluded from ranker training and analyzed separately |

Items 10 to 20 were offered and never exposed, so they are not negatives for the ranker. The fallback in step 3 changed what Dana saw, so those rows tell you about the fallback's exposure, not about the ranker. Step 9 shows why a hard no-repeat needs a reservation and not a filter.

## Alternatives and tradeoffs

The honest starting design has no model: a table of popular and recent items per category, refreshed on a schedule, filtered in SQL by categories Dana recently used, excluding her seen set within the window, and ordered by recency and a popularity score. It is explainable, cheap, has a small privacy surface, and will remain useful as the fallback in step 3. Add candidate sources and a ranker when you can show, from logged and A/B-tested evidence, that the baseline leaves value on the table.

<details class="knowledge-check">
<summary>Knowledge check: the server returns 20 items, and the client reports exposures for the first 9. A teammate says "we had 20 impressions, and a seen-filter Bloom filter with a 1% false-positive rate hides 1% of our recommendations." What is wrong with each claim?</summary>

The server made 20 *offers*; only the 9 with exposure events are known to have been shown, and the other 11 are not negatives. The 1% is the rate for items the user has not seen, not for all recommendations. If most candidates are already seen, the share of all candidates wrongly hidden is smaller, and if the filter holds more items than its capacity, the real rate is higher than 1%.

</details>

**Takeaway:** log offers and client exposures as separate facts, train on features as they were available at decision time, treat fallback and selection bias as things to label and analyze, say whether no-repeat is best-effort or reserved, and make deletion reach every log and rebuild.

## References

[^cov-stages]: Paul Covington, Jay Adams, and Emre Sargin, ["Deep Neural Networks for YouTube Recommendations,"](https://research.google.com/pubs/archive/45530.pdf) *Proceedings of the 10th ACM Conference on Recommender Systems (RecSys '16)*, 2016, §2 "System Overview" and §3 "Candidate Generation" (paper pp. 2–3), read in full from the PDF on 2026-10-23. Two stages; hundreds of candidates from millions; ranking can combine candidate sources whose scores are not directly comparable. Figures in the paper describe that system and are not targets.
[^cov-rank]: Covington, Adams, and Sargin, "Deep Neural Networks for YouTube Recommendations," §2 (offline metrics guide, live A/B for the final decision, offline and live results not always correlated) and §4 "Ranking" (impression data, scores per impression, expected watch time instead of click-through), paper pp. 2 and 5.
[^cov-time]: Covington, Adams, and Sargin, "Deep Neural Networks for YouTube Recommendations," §3.3 "Heterogeneous Signals," "Example Age" feature, and §3.4 "Label and Context Selection" with Figure 5 (paper pp. 3–5). The held-out-watch construction "leaks future information"; the authors use a rolled-back history instead, and set example age to zero at serving.
[^schnabel]: Tobias Schnabel, Adith Swaminathan, Ashudeep Singh, Navin Chandak, and Thorsten Joachims, ["Recommendations as Treatments: Debiasing Learning and Evaluation,"](https://arxiv.org/abs/1602.05352) ICML 2016 (PMLR 48). Only the abstract and introduction (p. 1) were read for this lesson, for the statements that recommender data is subject to selection bias, is missing not at random, and can be treated with propensity-based methods from causal inference. The conditions listed in this lesson for using propensities are the lesson's own cautions, not claims from the pages read.
[^redis-bloom]: Redis, ["Bloom filter,"](https://redis.io/docs/latest/develop/data-types/probabilistic/bloom-filter/) Redis documentation (latest), read in full and retrieved 2026-10-23. Absence is guaranteed and presence is an estimate; `BF.RESERVE` takes an error rate and capacity; when capacity is reached a filter scales with stacked sub-filters (default expansion 2) and presence checks get slower, and with `NONSCALING` the error rate grows past capacity; the page says Cuckoo filters allow deletions. That a standard Bloom filter cannot remove items is general Bloom-filter knowledge, covered in the linked lesson.
[^own]: The Bloom-filter measurements (a 9,586-bit array with 7 hashes, designed for 1,000 items at 1%, measured over 100,000 unseen probes in one run) and the reservation behavior (two PostgreSQL 16.14 sessions inserting the same `(user_id, item_id)` with `ON CONFLICT DO NOTHING`) are this lesson author's small experiments, not benchmarks or source claims. The visibility rule and windows in the trace are illustrative choices.
