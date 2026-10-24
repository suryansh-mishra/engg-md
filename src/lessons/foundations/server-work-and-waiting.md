---
title: "What a server does while it waits"
subtitle: "CPU work, I/O waits, and why await does not speed up a loop."
description: "Separate CPU-bound work from I/O waiting, compare thread-per-request with an event loop, and see why await frees the loop during I/O but does nothing for CPU work, and why waiting still consumes memory and connections."
readingTime: "5 min"
---

While the application waits for the database, is its processor busy? It depends on whether the wait is I/O or CPU work, and on how the server holds the waiting request.

## CPU work and I/O waits

**CPU-bound** work keeps a processor executing instructions: parsing JSON, validating input, encoding a response. **I/O** work waits on something outside the process, such as a socket or a disk. While the application waits for the database over [TCP](/notebook/tcp/), its processor has nothing to do for that request.

**Concurrency** means several tasks are in progress at once, possibly interleaved on one core. **Parallelism** means several tasks execute at the same instant, which needs several cores. One core can handle many waiting requests concurrently without ever running two of them in parallel.

## Two ways to hold a waiting request

A **thread-per-request** server gives each request an operating-system thread. A thread blocked on I/O uses no CPU, but it keeps its stack and other memory, and threads can run in parallel on several cores. An **event-loop** server handles many requests with few threads: a main loop runs one callback at a time, the operating system watches nonblocking network sockets, and some operations, such as certain file system, DNS lookup, crypto, and compression calls, go to a separate worker pool.[^node] The figure uses Node.js as one example. Many production servers use threads, and other runtimes differ in detail.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram comparing two concurrency models">
  <a href="/images/lessons/foundations/blocking-vs-event-loop.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the concurrency model comparison at full size">
    <img src="/images/lessons/foundations/blocking-vs-event-loop.svg" alt="Left: three threads, one running CPU work and two blocked on I/O, each blocked thread keeping its stack and memory. Right: one event loop running a callback at a time, handing socket I/O to the operating system and some work to a worker pool; a long CPU-bound callback delays every other callback." width="840" height="360" loading="lazy" />
  </a>
  <figcaption>Figure 1. Both models are common. They differ in what a waiting request costs, not in how fast CPU work runs.</figcaption>
</figure>

## `await` does not add a processor

In an event loop, `await db.query(...)` suspends that request so the loop can run other callbacks until the database replies. That is the gain: waiting no longer occupies a thread. The code between awaits still runs on the loop, and a long CPU-bound step delays every other callback behind it, whatever surrounds it with `await`.[^node] Moving CPU work off the loop needs another thread or process, such as a worker pool. That adds parallel capacity only up to the cores available and the pool's size.

Figure 2 uses example numbers on one CPU lane. Each request needs 1 ms of CPU to start and 1 ms to reply. Request 1 waits 4 ms on the database and request 2 waits 2 ms.

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable timeline of two overlapping requests on one CPU lane">
  <a href="/images/lessons/foundations/two-request-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the two-request timeline at full size">
    <img src="/images/lessons/foundations/two-request-timeline.svg" alt="Timeline in example milliseconds. The CPU lane runs request 1 handling from 0 to 1, request 2 handling from 1 to 2, sits idle from 2 to 4, then runs the request 2 reply from 4 to 5 and the request 1 reply from 5 to 6. Request 1 waits on the database from 1 to 5 and request 2 from 2 to 4." width="840" height="340" loading="lazy" />
  </a>
  <figcaption>Figure 2. Example timings: one CPU lane never runs two callbacks at once; only the database waits overlap.</figcaption>
</figure>

Both requests finish by 6 ms, with the CPU busy 4 of those 6 ms. A server that handled them strictly one after another would take 6 + 4 = 10 ms. The saving comes from overlapping the waits. CPU work was not made faster.

## Waiting still costs resources

A waiting request holds memory, a connection, and, in a threaded server, a thread. If a dependency slows down, requests pile up and can exhaust a thread pool or connection limit while CPU use stays low.[^builders] The same exhaustion can occur in an event loop, through memory and open connections. Slow dependencies are handled with timeouts, which [Timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) covers.

<details class="knowledge-check">
<summary>An event-loop server spends 200 ms of CPU encoding one huge response. A database reply for another request arrives 10 ms in. When is it handled, and does adding await to the encoder help?</summary>

Only after the current callback finishes, about 190 ms later, because the loop runs one callback at a time. Adding `await` does not help unless the encoding is split into smaller callbacks or moved to another thread or process.

</details>

**Takeaway:** classify a slow step as CPU-bound or I/O-bound first. Nonblocking I/O and `await` make waiting cheap; they do not shorten CPU work. Waiting still holds finite resources. The next question is what a write must wait for: [Reads, writes, and commit](/system/learn/reads-writes-and-commit/).

## References

[^node]: Node.js documentation, ["Don't Block the Event Loop (or the Worker Pool)"](https://nodejs.org/en/learn/asynchronous-work/dont-block-the-event-loop). The event loop runs JavaScript callbacks and fulfills nonblocking network I/O; the worker pool handles selected file system, DNS lookup, crypto, and zlib work; a blocked thread cannot serve other clients, and this applies to `await` and `Promise.then` code; few threads avoid per-thread memory and context-switch overhead. Describes Node.js, not every runtime.
[^builders]: Amazon Builders' Library, ["Timeouts, retries, and backoff with jitter"](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/), "Failures Happen." A client waiting longer than usual holds its resources longer, and many such requests can exhaust memory, threads, connections, or other limited resources.
