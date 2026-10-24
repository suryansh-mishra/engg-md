---
title: "Replay and rebuild"
subtitle: "Reprocessing stored events only reproduces the past when four things line up: retention, position, code, and side effects."
description: "Rebuild derived state by replaying a retained log from a known position, and check retention, snapshot position, code and schema versions, and external side effects before trusting the result."
readingTime: "8 min"
---

You fixed a bug in a counting job and want last week's numbers redone. A log that stores events lets you rewind and run the new code. Whether the new numbers are right depends on what the log still holds and what the job touches besides its own output.

## What replay is

Replay means re-reading retained events from a chosen position and running them through a processor. A Kafka-style log supports this because consuming does not delete events, and a consumer that finds a bug can rewind and re-consume after the fix.[^kafka1] The consumer's position is an offset, like a log sequence number in a database, and after a failure it resumes from the last recorded offset, so some messages are processed twice.[^ddia1]

A **rebuild** is replay that writes a new view or state. It is safest to write beside the old output and switch when checked, because the replay can use different code and a different destination.[^ddia2]

## Four things that decide the result

| Factor | What goes wrong | What to check |
| --- | --- | --- |
| Retention | Old segments were deleted, so the start of history is gone | The oldest retained offset versus the point you need |
| Snapshot position | State and log offset do not match, a log gap follows the snapshot, or the saved state already holds a bug | The snapshot records the exact offset it covers, the log is continuous after it, and the state was produced by trusted code |
| Code and schema version | New code reads old events differently, or old events carry an older schema | Which version of the code and event schema produced each range |
| External side effects | The replay sends emails, charges cards, or calls other services again | Whether each effect is idempotent, disabled, or sent to a sandbox |

**Retention.** Brokers delete old data by time or size, one whole segment at a time.[^kafka2] A consumer that falls behind the retention boundary misses messages.[^ddia1] A compacted topic is different: it keeps at least the latest value per key, and offsets do not change, so it can seed current state but cannot replay history.[^kafka2] Tombstones disappear after `delete.retention.ms`, 24 hours by default, so a consumer that lags longer can miss a delete.[^kafka2]

**Snapshot position.** Replaying everything is slow. A snapshot plus the log position it covers lets recovery start there. Flink defines a snapshot as a pointer into each source plus the operator state that resulted from processing events up to those positions.[^flink1] State can also be recovered from a changelog in a compacted topic, or rebuilt by replaying a short window.[^ddia3] A snapshot without its offset is not usable for this.

There are two valid ways to start a replay. One is an empty, known initial state plus the complete history from the first event. The other is a correct snapshot whose state covers everything before position S, plus a continuous retained log from S onward. Two shortcuts do not work:

- An older snapshot does not fill a gap. If the log between the snapshot and the oldest retained offset is missing, replaying from the retained part skips those events, and the state is wrong by exactly what they contained.
- Fixed code run after a snapshot does not repair the state that was saved. If the snapshot was written while the old code had a bug, the bug is already inside the state. Fixing it needs the original events, or a trusted way to correct that state.

These two rules are the lesson's reading of the definitions above, not a quoted claim.

**Code and schema version.** A replay can reproduce state when the events are immutable and the processing is a deterministic state machine, so that two runs over the same events give the same state. Auditors can run different code versions over the events and check for identical results.[^xu] Determinism breaks if the code reads the wall clock or other hidden input. Using event time removes the dependence on the clock, but it does not by itself make a streaming replay deterministic. A different arrival order, different watermarks, different handling of idle inputs, or a different late-drop decision can change which events a window includes.[^flink2] To reproduce a result you need at least stable timestamps, deterministic code, the same eligible inputs, and a consistent late-data policy. See [Event time, windows, and late data](/system/learn/event-time-windows-and-late-data/).

**External side effects.** State inside the stream framework can be made to replay exactly. Anything it sends outside, such as email, an external database, or a broker, is not rolled back by a restart.[^ddia4] One option is to store the source offset with each write, which works if replay order is the same, processing is deterministic, and no other writer is active, plus fencing during failover.[^ddia5] The idempotence rules are in [Idempotent consumers](/system/learn/idempotent-consumers/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/replay-and-rebuild.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/replay-and-rebuild.svg" width="960" height="540" loading="lazy" alt="A log of six segments with the oldest one deleted by retention. A state snapshot sits at a marked offset. A replay arrow starts at that offset, runs corrected code, and writes a new view. Four boxes list what must line up: retention, snapshot position, code and schema version, and external side effects." />
  </a>
  <figcaption>A replay needs a trusted start state and an unbroken log after it: either an empty known state with the complete history, or a correct snapshot at S with the log retained from S onward.</figcaption>
</figure>

## An illustrative sizing check

Suppose 600 GB of events are retained and a rebuild reads at 100 MB/s. That is 6,000 seconds, or 100 minutes, before any slowdown from live traffic sharing the broker. If the bug is 10 days old and retention is 7, the oldest 3 days are not there, so the rebuild covers only the retained 7 days. Starting from an older snapshot helps only if that snapshot's state is correct and the log after its position is continuous, so a snapshot taken 8 days ago leaves a gap, because the log between day 8 and day 7 is already deleted. An archive of the missing days would close it.

<details class="knowledge-check">
<summary>Knowledge check: a job replays three days of order events with fixed code and writes a new totals table. It also sends a "shipped" email per event. What is wrong with running it as is?</summary>

The totals table is safe to rebuild, but the email is an external side effect that replay repeats, so customers get duplicates. Disable or sandbox the email step during replay, or make it idempotent with a per-event key. Also confirm the log still covers all three days and the start offset matches the state you begin from.

</details>

**Takeaway:** replay is rewinding to a retained, known position and running chosen code. Check retention, the snapshot's offset, the code and schema version, and any external effects before claiming the rebuilt result matches the past.

## References

[^kafka1]: Apache Kafka documentation sources, read from the `apache/kafka` repository (`trunk` branch) on 23 Oct 2026: ["Introduction"](https://github.com/apache/kafka/blob/trunk/docs/getting-started/introduction.md), where events are not deleted after consumption and retention is a per-topic configuration; and ["Design"](https://github.com/apache/kafka/blob/trunk/docs/design/design.md), "Consumer Position," where a consumer can rewind to an old offset and re-consume after a bug is fixed.
[^ddia1]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed p. 498 (PDF p. 522). The offset is similar to a log sequence number; after a failure the consumer resumes from the last recorded offset, so some messages are processed twice; old segments are deleted and a consumer behind the retention boundary misses messages.
[^ddia2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 499-500 (PDF pp. 523-524). Consumers can reprocess by rewinding the offset, writing to a different output, possibly with different code. The "write beside the old output" advice is the lesson's operational reading of this.
[^kafka2]: Apache Kafka documentation sources, read from the `apache/kafka` repository (`trunk` branch) on 23 Oct 2026: ["Log"](https://github.com/apache/kafka/blob/trunk/docs/implementation/log.md), "Log" (data is deleted one log segment at a time, using time and size policies); and ["Design"](https://github.com/apache/kafka/blob/trunk/docs/design/design.md), "Log Compaction" (compaction guarantees at least the last value per key, a message's offset never changes, and a consumer that lags more than `delete.retention.ms`, default 24 hours, can miss delete markers).
[^flink1]: Apache Flink documentation, ["Fault Tolerance via State Snapshots"](https://nightlies.apache.org/flink/flink-docs-stable/docs/learn-flink/fault_tolerance/) (stable). A snapshot includes a pointer into each source plus the state resulting from having processed all events up to those positions; a savepoint is a manually triggered snapshot, for example for redeploys.
[^ddia3]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 529 (PDF p. 553). State recovery by snapshot, a compacted changelog topic, or replay of a short window.
[^xu]: Alex Xu and Sahn Lam, System Design Interview, Volume 2 (ByteByteGo, 2022), ch. 12 "Digital Wallet," printed pp. 359-360 (PDF pp. 360-361; scanned pages read by OCR). Reproducibility through immutable events and a deterministic state machine; auditors can run different code versions against the events and verify identical results.
[^ddia4]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed pp. 526-528 (PDF pp. 550-552). Exactly-once inside the framework is "effectively once"; once output leaves the processor (database, email, broker), a restart can duplicate the side effect.
[^ddia5]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 528 (PDF p. 552). Idempotence by storing the offset with the write assumes same-order replay, determinism, and no concurrent writer, and needs fencing on failover. The sizing check in this lesson is the lesson's own arithmetic.
[^flink2]: Apache Flink documentation, ["Timely Stream Processing"](https://nightlies.apache.org/flink/flink-docs-stable/docs/concepts/time/) (stable), read 23 Oct 2026. Event time gives consistent, deterministic results "in a perfect world," but waiting a finite period limits how deterministic it can be; elements can violate the watermark; with several inputs the watermark is the minimum, and idle inputs hold it back. The inference that these effects can change which events a window includes on a rerun is this lesson's.
