---
title: "Deadlock"
description: "Threads that wait on each other forever, and the lock-ordering habit that prevents it."
---

A deadlock is a state in which a set of threads or transactions each hold something and wait for something another member holds, so none can proceed. The classic conditions are mutual exclusion, hold-and-wait, no preemption, and circular wait; remove any one and deadlock cannot occur.[^ostep] The usual case is two threads taking two [mutexes](/notebook/mutex/) in opposite orders. A deadlock is not simply slowness, a busy system, or a long wait: it never resolves on its own, unlike contention that clears when the holder finishes. Databases handle it differently from threads. PostgreSQL detects a deadlock cycle and aborts one transaction, and its documentation advises locking rows in a consistent order to avoid it.[^pg] The common pitfall is treating the abort as an outage rather than an expected error, so the application should be ready to retry the transaction. In thread code, acquire locks in one global order and keep critical sections short. See [Concurrency](/os/#concurrency) and [locks and deadlocks](/system/learn/locks-and-deadlocks/).

[^ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, Operating Systems: Three Easy Pieces (version 0.91, 2014), ch. 32, "Common Concurrency Problems" (PDF p. 385): the four conditions for deadlock and prevention by lock ordering.
[^pg]: PostgreSQL documentation, ["Explicit Locking," §13.3.4 Deadlocks](https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-DEADLOCKS): deadlock detection, aborting one transaction, and consistent lock ordering.
