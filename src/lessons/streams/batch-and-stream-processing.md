---
title: "Batch and stream processing"
subtitle: "Choose between finite reruns and continuous updates by what each one makes cheap and what each one makes hard."
description: "Compare batch jobs over bounded input with stream processors over unbounded input, including latency, reruns, state, and the cost of keeping two pipelines."
readingTime: "7 min"
---

A team wants clicks per ad per minute. It can run a job each hour over the last hour of data, or keep a process running that updates the counts as each click arrives. Both are valid, and they fail differently.

## Bounded and unbounded input

A **batch job** reads a finite, fixed input, such as the files for one hour, and writes a complete output. In the basic model it treats its input as read-only and produces fresh output on each run. Its main performance measure is throughput, how much data it gets through.[^batch]

A **stream processor** consumes events that never finish arriving and keeps running. To batch an unbounded stream you must cut it into time chunks, for example one file per hour.[^stream1]

| | Batch | Stream |
| --- | --- | --- |
| Input | Bounded, fixed for the run | Unbounded, still arriving |
| Output appears | After the job finishes | Continuously, as events are processed |
| Typical delay | The chunk length plus run time | Seconds, plus waiting for stragglers |
| If the code is wrong | Fix it and rerun; a simple full-recompute job reads the whole bounded input again | Fix it, then replay from a stored position |
| Working state | Lives for one run | Must survive failures while the job runs |

## An illustrative timeline

Say clicks for 12:00 to 13:00 land in a file, and an hourly job starts at 13:00 and takes 20 minutes. A click at 12:10 shows up in the counts at 13:20, 70 minutes later. A stream job could show it within seconds. These numbers are only for illustration.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/batch-and-stream-processing.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/batch-and-stream-processing.svg" width="960" height="540" loading="lazy" alt="Two lanes on a shared time axis. In the batch lane, events accumulate in an hourly chunk, then a job runs and writes output after the chunk closes. In the stream lane, each event updates a running result almost immediately." />
  </a>
  <figcaption>Batch output arrives after the chunk closes. A stream updates its result as events arrive, so the result can change later.</figcaption>
</figure>

## What the stream pays for speed

- **No end to wait for.** A batch job can sort and merge its whole input. A stream never ends, so a sort-merge over all of it is not possible, and restarting from the beginning is not a normal recovery step.[^stream2]
- **State must survive.** A stream job keeps state per key, per window, or per tracked value, and that state must survive failures. A count is one number per key and window, so its state scales with the number of keys and open windows and with how long they are retained. Tracking distinct values per key needs more. A sliding aggregate such as a sum can keep a partial aggregate per open window instead of buffering every event, while a computation that needs the individual events must buffer them. A join needs enough retained history on each side to find its matches.[^stream3][^flinkw]
- **Results can change.** The processor must decide when a time window is done, and late events may revise it. [Event time, windows, and late data](/system/learn/event-time-windows-and-late-data/) covers that.
- **Fixing means replaying.** You correct a stream job by running it over stored events again, which needs the events and a defined start position. See [Replay and rebuild](/system/learn/replay-and-rebuild/).

## What batch pays for simplicity

Batch has no window-closing problem because it reads a closed input. Its costs are delay and reprocessing. In the simple full-recompute model, any change to the input means reprocessing the whole input.[^batch] Incremental or partitioned batch designs can reprocess only the changed or affected partitions, but then the pipeline must track which inputs changed and which outputs depend on them. That is this lesson's own note and is not from the cited page. A job's output is also normally used by other jobs only after it completes.[^batch]

## Two pipelines or one

Some systems run both. A fast streaming path gives approximate current numbers, and a batch path recomputes accurate ones later (the lambda architecture). The cost is maintaining two code bases that must agree. The alternative, usually called kappa, uses one streaming code path, and recomputes history by replaying the stored events through a separate instance of it.[^xu]

How events are stored and consumed is the topic of [Task queues and event logs](/system/learn/task-queues-and-event-logs/). Delay in a running consumer is covered in [Queue lag and backpressure](/system/learn/queue-lag-and-backpressure/).

<details class="knowledge-check">
<summary>Knowledge check: a team needs a fraud flag within seconds and a corrected daily report each morning. Which pieces suit batch, which suit a stream, and what is the risk of using both?</summary>

The seconds-level flag needs a stream processor, because batch output waits for the chunk to close and the job to finish. The morning report can be a batch job over closed, complete input, or a replay of stored events. The risk is two code paths computing "the same" number differently, so the team must test that they agree or use one path with replay.

</details>

**Takeaway:** batch works on a closed input and trades delay for a simple, repeatable rerun. A stream trades that simplicity for low delay, durable state, and decisions about when a result is final. Using both means keeping two pipelines consistent, or replaying one.

## References

[^batch]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 11, "Batch Processing," printed pp. 451-453 (PDF pp. 475-477). Bounded read-only input; output generated from scratch each run; throughput is the primary measure; any input change means reprocessing the whole input; output is usable by other jobs only after the job finishes.
[^stream1]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, "Stream Processing," printed pp. 487-488 (PDF pp. 511-512). Data is unbounded, and a batch process must divide it into chunks of fixed duration.
[^stream2]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 514 (PDF p. 538). A stream never ends, so sort-merge joins are unusable and restarting from the beginning is not viable. The lesson's "not a normal recovery step" is a paraphrase of that point.
[^stream3]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 12, printed p. 522 (PDF p. 546). A counter has fixed state, while sliding windows and joins need buffering. This lesson qualifies that contrast: state size depends on keys, windows, retention, and what is aggregated.
[^flinkw]: Apache Flink documentation, ["Windows"](https://nightlies.apache.org/flink/flink-docs-stable/docs/dev/datastream/operators/windows/) (stable), "Window Functions" and "Useful state size considerations," read 23 Oct 2026. `ReduceFunction` and `AggregateFunction` aggregate incrementally and store one value per window, whereas `ProcessWindowFunction` alone buffers all elements; sliding windows assign an element to several windows. Join history retention is the lesson's reasoning, not a quoted rule.
[^xu]: Alex Xu and Sahn Lam, System Design Interview, Volume 2 (ByteByteGo, 2022), ch. 6 "Ad Click Event Aggregation," printed pp. 172-174 (PDF pp. 176-178; scanned pages read by OCR). A streaming-versus-batch comparison; the lambda architecture needs two code bases; a kappa-style design recalculates data through a separate aggregation service reading from raw storage.
