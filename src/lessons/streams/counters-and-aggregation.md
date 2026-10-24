---
title: "Counters and aggregation"
subtitle: "A count is easy to keep and easy to corrupt: every retry, restart, and replay is a chance to add the same event twice."
description: "Keep aggregates correct under at-least-once delivery with stable event IDs, bounded deduplication, offsets saved atomically with state, and a clear view of what framework exactly-once does and does not cover."
readingTime: "8 min"
---

A click counter adds one per event. If the same click is delivered twice, the counter says two. Counting is simple until you ask what happens when the consumer crashes after adding but before acknowledging.

## Aggregation is a fold with state

An aggregation reads events and updates a small piece of state per key, such as a count per ad per minute. A basic counter keeps one number per key, or per key and window, so its state scales with the number of keys and open windows and how long they are kept, not with the number of events. Joins and computations that need the individual events keep more.[^ddia1] The state is the part that must survive failure, and the update is the part that must not repeat.

## Where duplicates come from

Delivery is usually at least once, so the same event can arrive again:

- The **producer** resends because it never saw an acknowledgment, even though the first send succeeded.
- The **consumer** processes an event, then fails before recording its position, and on restart reads the event again.[^xu1]

The ordering of the two steps decides which error you get. Save the position before the work and a crash loses the event. Save it after and a crash repeats the event.[^xu2] Exactly-once between those two needs an atomic step or an idempotent update, as the next sections show.

## Three ways to avoid double counting

| Approach | How it works | Boundary |
| --- | --- | --- |
| Dedup by event ID | Remember IDs seen; skip a repeat | Only as far back as the stored IDs reach |
| Store the position with the state | In one atomic update, write the dedup marker, the count and the source offset; skip events at or below the stored offset for that source partition | Stops consumer re-reads only, since a producer resend gets a new offset; needs stable per-key ordering and one fenced writer per key |
| Framework checkpoints | The framework snapshots state and source positions together and restores both | Covers the framework's state, not outside effects |

**Stable event IDs.** An ID must be created where the event originates and stay the same on every resend. An ID assigned on arrival at a broker or consumer makes each retry look new. Illustratively, three clicks `c1, c2, c3` with `c2` delivered twice give a count of 4 without dedup and 3 with it.

**Dedup boundaries.** A store of every ID forever is not affordable, so you keep IDs for a window. That window must be at least as long as the longest gap between a first delivery and a duplicate, including replays. A replay that starts before the window re-adds counts that the store has forgotten. Partition by the aggregation key so that all events for a key, and its dedup state, live in one place, and watch for hot keys that overload a single partition.[^xu3]

**The check and the mark must be one step.** Suppose the consumer asks "have I seen e42?", then adds 1, then records e42 as seen, as three separate writes. A crash after the add and before the mark means the redelivery is counted again. Reverse the order, marking first, and a crash after the mark and before the add loses the event for good. The fix is to write the ID marker, the counter change and the offset in a single atomic transaction on the store that holds the state, so after a crash either all three happened or none did. This is the lesson's reasoning; the sources above describe the failure orderings and atomic commit in general.[^xu2][^ddia3]

**Position with state.** The idea is to write the offset with the result. An offset has meaning only inside one source: store it per topic and partition, plus any generation or epoch if the log can be recreated, because a bare number like "offset 17" does not say which log it belongs to. Skipping everything at or below the stored offset is also safe only when each key's events keep a stable order in that partition, since a reordered or repartitioned stream can put an unseen event below the offset. When replay is in the same order, processing is deterministic and no other writer is active, a restart can skip what was already applied.[^ddia2]

**Fencing.** Failover adds a second risk: the old worker may still be running and may write late. A lease that merely expires does not stop it, because the old worker can be paused past the expiry and wake up thinking it still holds the lease. Instead, each handoff installs a higher fence token (an epoch number) in the store, and every write carries its token. The store checks the token and applies the write in one atomic step, rejecting any token lower than the highest seen. This is the standard fencing-token pattern, and DDIA only names fencing on failover as a requirement, so the mechanism here is the lesson's own explanation.[^ddia2]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/counters-and-aggregation.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/counters-and-aggregation.svg" width="960" height="540" loading="lazy" alt="A producer sends events with stable ids to a log and may resend one. A consumer checks an id store and a counter, and writes the count together with the last offset in one atomic update. A dashed outline marks the framework boundary, outside which a database or email is not covered." />
  </a>
  <figcaption>The ID marker, the count and the position are written in one atomic update. A producer resend is caught by ID, a consumer re-read by offset within its partition.</figcaption>
</figure>

## What framework exactly-once covers

Flink's guarantee is that every event affects the state Flink manages exactly once. It does not mean every event is processed exactly once, because recovery rewinds and replays.[^flink1] To extend this to a destination, sources must be replayable and sinks transactional or idempotent.[^flink1] Flink's two-phase commit sink aligns an external transaction, such as Kafka's, with checkpoints.[^flink2] Kafka transactions can write offsets atomically with output topics, and for other destination systems exactly-once generally requires cooperation from those systems.[^kafka1] An email, a payment API call, or an arbitrary database is outside that boundary unless it participates or is idempotent.[^ddia3] The retry side of that story is in [Idempotent consumers](/system/learn/idempotent-consumers/) and [Acknowledgments and redelivery](/system/learn/acknowledgments-and-redelivery/).

<details class="knowledge-check">
<summary>Knowledge check: a job counts payments per merchant with a 1-hour ID store. A replay starts from 3 hours back after an outage. What happens to the totals, and how do you avoid it?</summary>

Events older than the hour are no longer in the ID store, so any that were counted before are counted again. Either keep IDs for at least the replay depth, store the applied offset for each source partition in the same atomic update as each total and skip events at or below it (valid only while per-key order is stable), or rebuild the totals from scratch into a new table instead of adding to the old one.

</details>

**Takeaway:** give each event a stable ID at its origin, bound your deduplication window to cover the longest replay, and write the dedup marker, the count and the position they reflect in one atomic update, with a fence so only the current writer can commit. Framework exactly-once protects framework state, not arbitrary outside systems.

## References

[^ddia1]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed p. 522 (PDF p. 546). A counter has fixed state, while sliding windows and joins need buffering. This lesson narrows "fixed" to one number per key and window.
[^xu1]: Alex Xu and Sahn Lam, System Design Interview, Volume 2 (ByteByteGo, 2022), ch. 6 "Ad Click Event Aggregation," printed pp. 178-179 (PDF pp. 182-183; scanned pages read by OCR). Duplicate data comes from client resends and server outages; a consumer that fails before acknowledging re-consumes from the last saved offset.
[^xu2]: Alex Xu and Sahn Lam, System Design Interview, Volume 2 (ByteByteGo, 2022), ch. 6, printed pp. 180-182 (PDF pp. 185-187; the OCR of PDF p. 184 was empty). Saving the offset before sending downstream can lose data; saving it after the acknowledgment can duplicate; exactly-once needs a distributed transaction.
[^xu3]: Alex Xu and Sahn Lam, System Design Interview, Volume 2 (ByteByteGo, 2022), ch. 6, printed pp. 182-183 and 186 (PDF pp. 187-188 and 191). Partition by `ad_id`; hot spots. The dedup-window sizing advice is the lesson's reasoning, not a quoted rule.
[^ddia2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 528 (PDF p. 552). Idempotence via the offset stored with the write; assumptions are same-order replay, determinism, and no concurrent writer; fencing on failover.
[^flink1]: Apache Flink documentation, ["Fault Tolerance via State Snapshots"](https://nightlies.apache.org/flink/flink-docs-stable/docs/learn-flink/fault_tolerance/) (stable), "Exactly Once Guarantees" and "Exactly Once End-to-end." Exactly once means every event affects Flink-managed state exactly once, not that every event is processed once; end-to-end needs replayable sources and transactional or idempotent sinks.
[^flink2]: Apache Flink blog, ["An Overview of End-to-End Exactly-Once Processing in Apache Flink (with Apache Kafka, too!)"](https://flink.apache.org/2018/02/28/an-overview-of-end-to-end-exactly-once-processing-in-apache-flink-with-apache-kafka-too/) (2018). External systems must offer commit or rollback coordinated with checkpoints; the two-phase commit sink abstraction; a checkpoint start is the pre-commit phase. The post describes Flink 1.4-era behavior and Kafka 0.11 transactions.
[^kafka1]: Apache Kafka documentation sources, read from the `apache/kafka` repository (`trunk` branch) on 23 Oct 2026: ["Design"](https://github.com/apache/kafka/blob/trunk/docs/design/design.md), "Message Delivery Semantics." The idempotent producer and transactions (0.11.0.0 onward); the consumer's position is stored in an internal topic, so the offset can be written in the same transaction as output topics; exactly-once for other destination systems generally requires cooperation with them; at-least-once is the default.
[^ddia3]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 526-528 (PDF pp. 550-552). Exactly-once is "effectively once" inside the framework; outputs that leave the processor can duplicate on restart; atomic commit of outputs, state, and offsets works in restricted environments.
