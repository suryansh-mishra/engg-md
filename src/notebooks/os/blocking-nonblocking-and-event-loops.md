---
title: "Blocking, nonblocking, and event loops"
subtitle: "What it means for a call to block, how readiness APIs let one thread watch many sockets, and what an event loop makes you do yourself."
description: "Compare blocking, nonblocking, and event-driven I/O, handle EAGAIN and partial writes, use readiness notification correctly (level versus edge), and design handlers that do not stall the loop."
readingTime: "10 min"
---

A server with ten thousand idle connections cannot afford ten thousand idle threads in every design. There are two broad answers: let threads block, and let the kernel run the others, or never block, and wait for the kernel to say which descriptor is ready. Each moves some work from the scheduler to your code.

## Blocking and nonblocking calls

A **blocking** call suspends the calling thread until it can finish or fail. A **nonblocking** call, on a file description with `O_NONBLOCK` set, does not wait for I/O readiness: if it cannot proceed it fails with `EAGAIN` or `EWOULDBLOCK`.[^read] POSIX allows these two error numbers to differ, so portable code tests both. This is not an error to log. It means "try again when the descriptor is ready". It is also not a hard bound on how long the call takes: the call can still be delayed by a page fault, a lock inside the kernel, or the scheduler.

Three rules cover most of the trouble:

- **Partial results are normal.** A nonblocking `write` may accept only part of the buffer, and a `read` may return less than a whole message. Keep the unsent suffix and your parsing state.
- **Blocking is a property of the open file description, not the function or the descriptor number.** The same `read` call blocks on one file and returns `EAGAIN` on another. `O_NONBLOCK` is a file status flag, so `dup()` and `fork()` copies share it: setting it through one descriptor changes it for all of them, including in a child process.
- **Nonblocking does not make disk reads asynchronous.** Regular-file reads are served from the page cache or from storage. A flag does not give you readiness notification for them, and Linux `epoll` rejects regular files and directories with `EPERM`.[^epollctl]

## The event loop

The book presents the event loop as wait for events, then handle each one with a small piece of code. While a handler runs it is the only thing happening, so choosing the next event is the scheduling decision.[^ostep-loop] A readiness call such as `select`, `poll`, `epoll_wait`, or `kqueue` reports which descriptors can be read or written without blocking.[^poll] The book's first example uses `select`.[^ostep-select]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/event-loop-readiness.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/event-loop-readiness.svg" width="960" height="540" loading="lazy" alt="Left: a four-step loop of waiting for readiness, getting ready descriptors, running a short handler, and keeping unsent bytes before waiting again. Right: two timelines of the same work. One blocking 200 millisecond handler stalls everything, while the same work in 20 millisecond slices lets other events run. Bottom: notes on readiness versus completion, level versus edge triggering, and that Linux epoll rejects regular files." />
  </a>
  <figcaption>Figure 1. The loop is simple. The discipline is that every handler returns quickly.</figcaption>
</figure>

The [example](/examples/os/event_loop.py), in Python's standard `selectors` module, runs a server and three clients in one thread over loopback. Each client sends 1 MiB and the server echoes it back:

```text
demo 1: KqueueSelector; 3 clients echoed 1048576 bytes each, all lengths and checksums match
        partial sends seen: True; server paused reading for backpressure: True
demo 2: longest heartbeat gap with one blocking handler 0.21 s, with the job split into slices 0.03 s
```

This ran three times on macOS with Python 3.14, whose default selector is `kqueue`. On Linux the same code would use `epoll`, but that was not executed. The heartbeat gaps are timings, so they vary by a few milliseconds.

What the output shows:

- **Partial sends happen.** The client offers the rest of its buffer on every writable event, and the kernel takes only what its socket buffer allows. The loop records how much was accepted and continues later.
- **Backpressure is a decision.** When a connection's unsent echo data exceeds a limit, the server stops reading from it until the backlog drains. Without that rule, a fast sender and a slow receiver grow memory without bound. See [queue lag and backpressure](/system/learn/queue-lag-and-backpressure/).
- **One blocking handler stalls everything.** A 200 ms `sleep` inside a handler made the periodic heartbeat late by about that much. The same 200 ms of work, split into 20 ms steps that return to the loop, cost the heartbeat only about 30 ms.

## Level-triggered and edge-triggered readiness

A level-triggered API reports a descriptor as ready as long as data remains. An edge-triggered API reports only when the state changes. In the Linux man page's example, a pipe has 2 kB written, the program reads 1 kB, and the next `epoll_wait` on an edge-triggered descriptor can block even though 1 kB remains.[^epoll] For edge-triggered use, the man page recommends nonblocking descriptors, and waiting for a new event only after a read or write returns `EAGAIN`, meaning you drained the descriptor.[^epoll] Draining has its own hazard: under continuous input, a loop that reads until `EAGAIN` on one descriptor can monopolize the thread and starve the others. Give each handler a budget (a byte or iteration limit). If the budget runs out before `EAGAIN`, no new edge will arrive for the remaining data, so keep the descriptor on a user-space ready list and service it again before blocking for new events. Level-triggered mode is more forgiving and a sensible default.

Readiness is also a hint. A descriptor may be reported ready and then a read still finds nothing, for example after a spurious readiness notification, so handlers must still be prepared for `EAGAIN`.[^poll]

## What you take on

| Concern | Threads | Event loop |
| --- | --- | --- |
| Waiting for I/O | Thread blocks; the kernel runs others | Loop waits once, handlers must never wait |
| Per-request state | On the thread's stack | In your own structure, a "continuation" you must save and look up |
| Locks | Needed for shared data | Not needed for a single-threaded loop, but needed again once you add threads |
| CPU use | Can use all cores, subject to the runtime and workload | One loop uses one core; scale with one loop per core or worker pool |
| Slow or blocking call | Delays that thread, and anything waiting on a lock or pool it holds | Delays everything on the loop |
| Debugging | Real stacks | Stack shows only the loop, so context must be logged |

The book states the first rule bluntly: do not make blocking calls in an event-based server.[^ostep-block] It also names the cost: since the handler's state is no longer on a stack, you must package it as a continuation and find it again when the I/O completes, which the book calls manual stack management.[^ostep-state] And on a multicore machine, running several handlers in parallel brings the locks back.[^ostep-multi] Most production systems are a hybrid: an event loop for network readiness, plus a thread pool for blocking file access, DNS, compression, or heavy computation, with bounded queues between them as in [workers and bounded concurrency](/system/learn/workers-and-bounded-concurrency/).

For disk I/O the book describes asynchronous I/O interfaces that start a request and let you check completion later. Where they are missing, it describes using a thread pool for outstanding I/O.[^ostep-aio] Readiness APIs tell you that a call will not block, while completion APIs tell you that a requested operation has finished. Those are different contracts, so check which one an API gives you.

## Failure trace: the slow handler

1. An event-loop service handles requests on one thread. A new feature calls a synchronous resolver, or compresses a large body, inside a handler.
2. Under normal load that takes 2 ms. During an upstream DNS slowdown it takes 800 ms.
3. While that handler runs, no other socket is read, no timer fires, and the health check endpoint on the same loop cannot answer.
4. The load balancer marks the instance unhealthy, traffic moves to others, and they slow down for the same reason.
5. The fix is structural: bound the work per handler, move blocking calls to a worker pool, set timeouts, and measure loop lag as a first-class metric. The principle is the one in [tail latency and saturation](/system/learn/tail-latency-and-saturation/): a queue of waiting work is invisible until you measure its delay.

<details class="knowledge-check">
<summary>An edge-triggered reader receives one readiness event, reads 4 KiB, and goes back to waiting. The peer sent 10 KiB. What can go wrong?</summary>

The remaining 6 KiB can sit in the socket buffer with no new event, because edge-triggered mode reports changes, not remaining data. The connection appears to hang. Read until the call returns `EAGAIN`, within a per-event budget; if the budget ends first, keep the descriptor on a ready list and service it again before blocking. Or use level-triggered mode.

</details>

**Takeaway:** nonblocking I/O is a contract with the loop. Keep every handler short, treat `EAGAIN` and partial transfers as normal, drain edge-triggered descriptors within a budget, put blocking work on bounded pools, and bound per-connection buffers so slow peers cannot exhaust memory.

## References

[^ostep-loop]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 33 "Event-based Concurrency (Advanced)," footers read as version 0.90, chapter-local pp. 1-2 (PDF pp. 394-395), the event loop and scheduling control. Chapter 33 begins at PDF p. 394.
[^ostep-select]: OSTEP ch. 33 (v0.90), chapter-local pp. 2-4 (PDF pp. 395-397), `select` and the blocking versus nonblocking interface aside.
[^ostep-block]: OSTEP ch. 33 (v0.90), chapter-local p. 5 (PDF p. 398), "Don't block in event-based servers."
[^ostep-aio]: OSTEP ch. 33 (v0.90), chapter-local pp. 5-8 (PDF pp. 398-401), asynchronous I/O and the hybrid thread-pool alternative.
[^ostep-state]: OSTEP ch. 33 (v0.90), chapter-local p. 8 (PDF p. 401), manual stack management and continuations.
[^ostep-multi]: OSTEP ch. 33 (v0.90), chapter-local p. 9 (PDF p. 402), multiple CPUs bring back synchronization.
[^read]: Linux man-pages 6.19, [read(2)](https://man7.org/linux/man-pages/man2/read.2.html): `EAGAIN` and `EWOULDBLOCK` on a descriptor marked `O_NONBLOCK`. [errno(3)](https://man7.org/linux/man-pages/man3/errno.3.html) says these two may have the same value, which is why portable code checks both. That `O_NONBLOCK` is a file status flag stored in the open file description, shared by `dup` and `fork` copies, follows [open(2)](https://man7.org/linux/man-pages/man2/open.2.html). The budgeted-drain advice is this lesson's engineering recommendation, not from the man pages.
[^epollctl]: Linux man-pages 6.19, [epoll_ctl(2)](https://man7.org/linux/man-pages/man2/epoll_ctl.2.html): `EPERM` when the target file does not support epoll, for example a regular file or directory.
[^epoll]: Linux man-pages 6.19, [epoll(7)](https://man7.org/linux/man-pages/man7/epoll.7.html): level-triggered and edge-triggered behavior, the pipe example, and the nonblocking-plus-`EAGAIN` recommendation.
[^poll]: Linux man-pages 6.19, [poll(2)](https://man7.org/linux/man-pages/man2/poll.2.html): "ready" means the requested operation will not block, and its BUGS section points to spurious readiness notifications discussed in select(2). The `kqueue` selector and the macOS run come from my own execution of the example.
