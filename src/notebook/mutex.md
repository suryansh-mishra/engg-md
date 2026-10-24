---
title: "Mutex"
description: "A lock that lets one thread at a time into a critical section, owned by the thread that holds it."
---

A mutex, short for mutual exclusion, is a lock that allows one thread at a time to run a critical section, the code that touches some shared data. A thread locks it before the section and unlocks it after; others that try to lock it wait. POSIX gives a mutex an owner: the thread that locked it is the one that must unlock it, and unlocking from another thread is undefined for a normal mutex and an error for error-checking and recursive types.[^posix] A mutex protects a stated invariant, not a variable by magic; every access to the shared data must take the same lock. It is not a [semaphore](/notebook/semaphore/), which counts permits and has no owner. The common pitfalls are forgetting to unlock on an error path, holding a lock while doing slow I/O or calling unknown code, and taking several locks in different orders, which can cause [deadlock](/notebook/deadlock/). Keep critical sections short and always acquire locks in one agreed order. See [Concurrency](/os/#concurrency) and [locks and deadlocks](/system/learn/locks-and-deadlocks/).

[^posix]: The Open Group, [POSIX.1-2024, `pthread_mutex_lock()`](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_mutex_lock.html): mutex ownership and the behavior of unlocking by a non-owner.
