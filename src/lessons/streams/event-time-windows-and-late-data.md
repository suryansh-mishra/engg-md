---
title: "Event time, windows, and late data"
subtitle: "Group events by when they happened, estimate when a window is complete, and decide in advance what happens to stragglers."
description: "Separate event time from processing time, use watermarks as a configured estimate of progress rather than proof, and choose an explicit policy for late events and corrected output."
readingTime: "9 min"
---

A phone records a tap at 12:04 while offline and uploads it at 12:20. Which minute does that tap belong to? Your answer decides whether the counts describe user behavior or just when your servers happened to receive data.

## Two clocks

**Event time** is when the event happened, as recorded in the event. **Processing time** is when your processor sees it. Processing time is the simplest and lowest latency, but nondeterministic: the same input gives different results on a different run.[^flink1]

Processing-time windows break when the processor lags. In this illustrative case a consumer is stalled for 200 seconds and then catches up, while the real rate is a steady 60 events per minute:

| Minute | By event time | By processing time |
| --- | --- | --- |
| 3 | 60 | 20 |
| 4 and 5 | 60 each | 0 |
| 6 | 60 | 220 |

The processing-time view shows a dip and a spike that never happened.[^ddia1]

Event time makes results more stable, but it does not by itself make a streaming rerun identical. Flink's documentation says that in a perfect world event time gives consistent, deterministic results regardless of arrival order, but that waiting only a finite time limits how deterministic an application can be.[^flink1] A rerun can differ if a different arrival order produces different watermarks, if an idle input is treated differently, or if an event included the first time is dropped as late the second time. To reproduce a result you need at least stable timestamps, deterministic code, the same eligible inputs, and the same late-data policy. A bounded batch job that groups a fixed input by timestamp is simpler, because nothing is still arriving.[^ddia1]

## Windows

A window groups events by time. Tumbling windows are fixed and do not overlap, sliding (hopping) windows overlap, and session windows end after a gap with no events.[^flink1] State per key and window depends on what you compute. A count is one number, and overlapping windows can each keep a partial aggregate such as a running sum rather than every event. Computations that need the individual events, and joins, retain more history.[^ddia2][^flink4] Xu and Lam note that sliding windows suit questions such as top-N over the last M minutes.[^xu]

## Watermarks: an estimate, not a proof

When can you close the 12:00 to 12:05 window? A **watermark** is a marker flowing with the data that declares event time has reached some value `t`, so no more elements with timestamp at or below `t` should arrive. The word is *should*: elements can still violate it, and in real setups some can be arbitrarily delayed.[^flink2] The watermark is your configured guess, and a wrong guess shows up as late data.

Flink's bounded-out-of-orderness strategy makes the guess explicit. Its example generator emits `max timestamp seen - out-of-orderness bound - 1 ms`.[^flink3] With a 10-second bound, an event stamped 12:05:10.000 moves the watermark to 12:04:59.999, the last millisecond of the 12:00 window. A larger bound waits longer for stragglers, so windows tend to fire later. How much later depends on watermark progress, idle inputs, and when the window emits.[^flink2] This bound is not Flink's *allowed lateness*, which is a separate window setting for how long window state is kept after the watermark passes the window end.[^flink4]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/event-time-windows-and-late-data.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/event-time-windows-and-late-data.svg" width="960" height="540" loading="lazy" alt="A timeline of event time with a five-minute window ending at 12:05. A watermark line trails the newest event timestamp by the configured bound. An event stamped inside the window arrives after the watermark has passed the window end and is marked late, with three policy options listed." />
  </a>
  <figcaption>The watermark trails the newest event time by a configured bound. An event behind it is late.</figcaption>
</figure>

Two operational details follow. An operator with several inputs uses the minimum of their watermarks, so one idle or slow partition can hold everything back; Flink offers an idleness setting to exclude idle inputs.[^flink3] Also, Xu and Lam use "watermark" for an extra wait added to a window, for example 15 seconds. The idea is similar, but it is not Flink's progress marker, and they note that it does not handle long delays.[^xu]

## Decide the late-data policy

A late event is one whose window has already been judged complete. Pick one policy on purpose:

| Policy | Effect | Cost |
| --- | --- | --- |
| Drop and count | Results stay final | Undercount; watch the dropped-event metric |
| Allowed lateness (a window setting) | Window state is kept until the watermark passes the window end plus the lateness, and late events can fire the window again | Downstream sees updates for the same window and must replace, not add |
| Side output or correction | Late events go to a separate stream or a later fix | Consumers need a way to apply corrections or retractions |

Flink's default allowed lateness is 0, so late elements are dropped unless you configure otherwise.[^flink4] DDIA describes the two broad options as dropping stragglers and tracking them, or publishing a correction that may retract the earlier output.[^ddia3] For very late data, Xu and Lam describe an end-of-day reconciliation.[^xu]

Device clocks cannot be trusted. One correction compares the device's send time, the server's receive time, and the device's event time, and assumes negligible network delay and a stable clock offset.[^ddia4] See [Clocks and causality](/system/learn/clocks-and-causality/) for why timestamps are weak evidence.

<details class="knowledge-check">
<summary>Knowledge check: a 5-minute window covers 12:00 to 12:05, with a 30-second out-of-orderness bound and allowed lateness of 10 seconds. The newest event time seen is 12:06:00, so the watermark is 12:05:29.999. An event stamped 12:04:40 arrives now. Is it still counted?</summary>

No. It is behind the watermark, so it is late, and the 10 seconds of allowed lateness do not save it. Flink keeps the window's state only until the watermark passes the window end plus the allowed lateness, here about 12:05:10, and the watermark is already at 12:05:29.999. The event is dropped, or goes to a side output if one is configured. It could update the window only if the window state were still retained, which needs an allowed lateness of more than about 30 seconds. Even then, whether the result fires again depends on the trigger. Treat a count as final only under the stated policy.

</details>

**Takeaway:** group by event time for stable results, treat the watermark as a configured estimate of progress rather than proof that nothing older will arrive, and write down what happens to late events and how corrected output reaches readers.

## References

[^flink1]: Apache Flink documentation, ["Timely Stream Processing"](https://nightlies.apache.org/flink/flink-docs-stable/docs/concepts/time/) (stable). Processing time is the machine's clock, simple and low-latency but nondeterministic; event time is embedded in records and, in a perfect world, gives consistent, deterministic results regardless of arrival order, but waiting a finite time limits how deterministic it can be; tumbling, sliding, and session windows. The minute table is the lesson's own illustration (event rate 1 per second, stall from second 200 to 400, then 10 events per second of catch-up).
[^ddia1]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed pp. 518-519 (PDF pp. 542-543). Batch using event timestamps is deterministic; processing-time windows break under lag, and a backlog replay after a redeploy shows a false spike while the true rate was steady.
[^ddia2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 522 (PDF p. 546). Window types; a counter has fixed state, while sliding windows and joins need buffering. This lesson qualifies that contrast, because state size depends on keys, windows, retention, and whether partial aggregates are enough.
[^flink2]: Apache Flink documentation, ["Timely Stream Processing"](https://nightlies.apache.org/flink/flink-docs-stable/docs/concepts/time/) (stable). A watermark with value t declares that event time has reached t, meaning there should be no more elements with timestamp t or older; elements can violate this; "in many real world setups, certain elements can be arbitrarily delayed"; delaying the watermark by too much causes delay in evaluating event-time windows. Multi-input operators use the minimum of input watermarks.
[^flink3]: Apache Flink documentation, ["Generating Watermarks"](https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/event-time/generating_watermarks/) (stable). `forBoundedOutOfOrderness`; the sample generator emits `currentMaxTimestamp - maxOutOfOrderness - 1` (the bound is the out-of-orderness setting, not allowed lateness); idle inputs hold back the watermark and `withIdleness` addresses this. The 12:05:10 arithmetic was checked with a short script and rests on that formula.
[^flink4]: Apache Flink documentation, ["Windows"](https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/operators/windows/), "Allowed Lateness." Late elements are dropped by default; allowed lateness defaults to 0; elements arriving after the watermark passes the window end but before it passes the window end plus the lateness are still added, and Flink keeps window state until the lateness expires; a late element can make the window fire again with `EventTimeTrigger`; `sideOutputLateData` collects discarded late data. "Window Functions" and "Useful state size considerations": `ReduceFunction` and `AggregateFunction` store one value per window, whereas `ProcessWindowFunction` alone buffers all elements; sliding windows assign an element to several windows. The 12:05:10 cutoff in the knowledge check applies that rule to this lesson's numbers.
[^ddia3]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 520 (PDF p. 544). Stragglers can be dropped and counted as a metric, or a correction can be published, possibly retracting earlier output.
[^ddia4]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 521 (PDF p. 545). Device clocks are untrusted; the three-timestamp offset adjustment assumes negligible network delay and a stable offset; "no more events before t" markers need per-producer tracking.
[^xu]: Alex Xu and Sahn Lam, System Design Interview, Volume 2 (ByteByteGo, 2022), ch. 6 "Ad Click Event Aggregation," printed pp. 175-177 (PDF pp. 179-181; scanned pages read by OCR). Event time versus processing time; "watermark" as an extension of the window, with a longer one raising latency; the watermark does not handle long delays; end-of-day reconciliation; sliding windows for top-N over the last M minutes.
