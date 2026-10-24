---
title: "Condition variable"
description: "A way for threads to wait until a condition on shared state becomes true; always re-check it in a loop."
---

A condition variable lets a thread wait until some condition on shared data holds. It is always used with a [mutex](/notebook/mutex/) that guards that data. `pthread_cond_wait` atomically releases the mutex and blocks the thread, then re-acquires the mutex before returning.[^wait] A condition variable does not contain the condition. The predicate lives in your data, such as "queue not empty", and the wait must be inside a `while` loop that re-tests it, because a wakeup can be spurious, and another thread may have consumed the item first.[^wait] A signal is not a stored permit: if nobody is waiting, `pthread_cond_signal` has no effect, so a later waiter still blocks unless it first sees the predicate already true.[^signal] That makes it different from a [semaphore](/notebook/semaphore/), which remembers its count. The common pitfall is using `if` instead of `while`, or changing the shared state without holding the mutex, which allows a lost wakeup. Change the predicate under the lock, then signal. See [Concurrency](/os/#concurrency).

[^wait]: The Open Group, [POSIX.1-2024, `pthread_cond_wait()`](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_cond_wait.html): atomic release and block, spurious wakeups, and re-evaluating the predicate.
[^signal]: The Open Group, [POSIX.1-2024, `pthread_cond_signal()`](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_cond_signal.html): no effect if no thread is blocked.
