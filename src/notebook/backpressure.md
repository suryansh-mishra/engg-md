---
title: "Backpressure"
description: "Slowing or refusing a producer so a slower consumer is not buried, which is more than having a queue."
---

Backpressure is a signal, or the effect of one, that tells upstream work to slow down because a downstream stage cannot keep up. It can be explicit, like a TCP receive window or a consumer requesting only a number of items, or implicit, like a full bounded buffer that blocks the writer or makes the server return an overload error.[^node] [^rs] A queue alone is not backpressure. An unbounded queue hides the problem, because latency and memory grow until something fails, and a bounded queue helps only if full means that the producer must wait, drop, or fail rather than silently piling on. It also applies at larger scale: callers must handle a rejection or delay, otherwise retries add load. The common pitfall is adding a queue to "absorb" sustained overload; it can only smooth bursts. Decide the limit, and what happens when it is reached. See [queue lag and backpressure](/system/learn/queue-lag-and-backpressure/) and [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/).

[^node]: Node.js, ["Backpressuring in Streams"](https://nodejs.org/en/learn/modules/backpressuring-in-streams): a buildup of data behind a buffer; Unix pipes and TCP as flow-control examples.
[^rs]: Reactive Streams, [specification v1.0.4](https://github.com/reactive-streams/reactive-streams-jvm/blob/v1.0.4/README.md): subscribers signal demand so publishers send no more than requested.
