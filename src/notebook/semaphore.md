---
title: "Semaphore"
description: "A counter of permits that threads wait on and post to, with no owner."
---

A semaphore is a non-negative counter with two operations. Wait, also called P, takes a permit and blocks if none is available; post, also called V, adds one and may wake a waiter. POSIX specifies that the value never falls below zero, and any thread may post, not only the one that waited.[^posix] That is the key difference from a [mutex](/notebook/mutex/): a semaphore counts permits and has no owner, so it can signal between threads, such as a producer announcing an item, or limit concurrency to N. A binary semaphore acts like a lock but lacks ownership checks.[^ostep] Posting without a prior wait is normal for event signaling, as when a producer posts once per item it makes. The pitfall is over-release when permits represent a resource: an extra post, or one on an error path, silently raises capacity above N. A semaphore holds no shared data, only a count. Use a mutex for exclusion, and a [condition variable](/notebook/condition-variable/) when waiting on a predicate. See [Concurrency](/os/#concurrency).

[^posix]: The Open Group, [POSIX.1-2024, `sem_post()`](https://pubs.opengroup.org/onlinepubs/9799919799/functions/sem_post.html) and [`sem_wait()`](https://pubs.opengroup.org/onlinepubs/9799919799/functions/sem_wait.html): the value is never negative; any thread can post.
[^ostep]: R. Arpaci-Dusseau and A. Arpaci-Dusseau, Operating Systems: Three Easy Pieces (version 0.91, 2014), ch. 31, "Semaphores" (PDF pp. 361-378): semaphores as locks and as ordering tools.
