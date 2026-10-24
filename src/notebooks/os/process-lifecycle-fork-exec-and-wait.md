---
title: "Process lifecycle: fork, exec, and wait"
subtitle: "Unix splits process creation into copy, replace, and collect. Each step has a failure mode a launcher must handle."
description: "Trace fork, exec, exit, and wait: what the child inherits, what exec replaces, why a zombie exists, and how to tell a failed exec from a program that exited with an error."
readingTime: "9 min"
---

On Unix a process is created by **`fork()`**, which duplicates the caller; its program is replaced by **`exec`**; and its death is acknowledged by the parent with **`wait`**. A launcher, whether a shell, a supervisor, or a CI runner, is the code that sequences these three, and most of its bugs are in the gaps between them.

## The three steps

`fork()` returns twice. The parent receives the child's PID, and the child receives 0. The child is a near-copy, with its own address space, registers, and program counter, and it resumes as if it had called `fork()` itself rather than starting at `main()`. Which of the two runs first is up to the scheduler, so the order of their output is not fixed.[^fork-book] Linux implements this with copy-on-write pages, so the main cost at `fork()` time is duplicating page tables and creating a new task structure;[^fork-man] [Copy-on-write and process memory](/os/#memory) covers what happens on the first write.

`exec` does not create a process. It replaces the running program image, so the PID stays the same.[^exec-book] Several things carry across or reset in ways that matter to launchers:

- Open descriptors stay open unless marked close-on-exec (`FD_CLOEXEC`).[^exec-man]
- Every thread other than the caller is destroyed, and mutexes and condition variables do not survive.[^exec-man]
- Handlers for caught signals are reset to the default; ignored signals stay ignored.[^exec-man]

Keeping `fork` and `exec` separate is deliberate. Between them the child can rearrange its own state without a special API for every case. A shell redirects `>` by closing standard output and opening the file in the child before calling `exec`; the new program inherits descriptor 1 without knowing.[^redirect]

`wait()` or `waitpid()` blocks by default until a child changes state, and returns its **status**: normal exit with a code, or termination by a signal. With `WNOHANG`, `waitpid()` returns 0 immediately if no child has changed state, which is what a `SIGCHLD`-driven reaping loop uses. A child that has exited but not been waited for becomes a **zombie**. The kernel keeps only its minimal record, namely the PID, termination status, and resource usage, so a parent can still collect them. A zombie holds a slot in the process table until reaped, and if that table fills, no new processes can be created.[^zombie] If the parent dies first, its children are adopted by `init` or a designated subreaper, which reaps them.[^zombie]

`SIGCHLD` has a trap. Its default disposition is "ignore", but that does not reap anything: children still become zombies. Explicitly setting it to `SIG_IGN` (or using `SA_NOCLDWAIT`) is a different, POSIX-specified behaviour: terminated children do not become zombies, and `wait()` blocks until all children have ended and then fails with `ECHILD`, so no individual child's status is ever available.[^zombie] A launcher that needs exit statuses must not do that.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/os/fork-exec-wait-lifecycle.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/os/fork-exec-wait-lifecycle.svg" width="960" height="540" loading="lazy" alt="Two lanes, parent above and child below. The parent calls fork and gets the child's PID; the child starts as a copy and gets zero. The child execs a new program with the same PID, then exits and becomes a zombie. The parent's waitpid returns the exit status and the zombie is released. Notes below cover a never-waited zombie, an orphan adopted by init, and a failed exec." />
  </a>
  <figcaption>Figure 1. The child's entry stays until the parent waits.</figcaption>
</figure>

| State | What the kernel still holds | How it ends |
| --- | --- | --- |
| Running (forked, then exec'd) | Full process: memory, descriptors, scheduling state | Exit, or killed by a signal |
| Zombie | PID, status, resource usage | The parent's `wait`, or adoption and reaping after the parent exits |
| Reaped | Nothing | The PID may be reused later |

## Telling failure modes apart

A launcher that sees exit status 127 cannot tell whether `exec` failed (command not found) or the program really chose 127. The [complete example](/examples/os/spawn_wait.c) narrows that gap with a pipe whose write end is close-on-exec. If `exec` succeeds, the kernel closes the pipe and the parent reads end-of-file; if it fails, the child writes `errno` into the pipe, retrying on `EINTR` and short writes, before `_exit(127)`. The parent reads until it has the whole record or end-of-file, then always calls `waitpid()`.

End-of-file with no bytes means only that **no exec error was reported**. It is not proof that `exec` succeeded: the child could be killed between `fork()` and `exec`, or fail to write the record, and the parent would see the same empty pipe. The wait status is the second piece of evidence, but it cannot always settle the question: a child killed by a signal before `exec` and a program killed by a signal after `exec` look alike. So the parent reports "no exec error reported", never "exec succeeded", and a partial or unreadable record is reported as *startup uncertain* rather than guessed. If you need certainty that the new program is running, the program itself must signal it, for example by writing to an inherited pipe once it has started.

It compiled warning-free with `-Wall -Wextra -Wpedantic` and ran three times on macOS with Apple clang with identical output. The uncertain-startup branch is reasoned about, not exercised here, because forcing a failed pipe write inside the child would need fault injection:

```text
sh -c 'exit 7'         no exec error reported; exited with status 7
missing program        exec failed: No such file or directory
shell kills itself     no exec error reported; killed by signal 15
```

The core of the child path is deliberately tiny, because after `fork()` in a program that might have other threads only async-signal-safe functions are guaranteed safe until `exec`, and `write()` is one of them:[^fork-threads]

```c
if (pid == 0) {
    close(pipefd[0]);
    execvp(argv[0], argv);
    int err = errno;
    /* If the record cannot be written, the parent sees a short record or none. */
    (void)write_full(pipefd[1], &err, sizeof err);
    _exit(127); /* not exit(): do not run the parent's atexit handlers or flush its buffers */
}
```

The example program is single-threaded, so `execvp()` is acceptable there. A multithreaded launcher should resolve the path beforehand, or use `posix_spawn()`, which the platform may implement without running arbitrary code in a duplicated address space.

## Failure trace: a supervisor that never waits

1. A supervisor starts a short-lived helper for every job with `fork()` and `exec`.
2. It never calls `wait()` and has not set up `SIGCHLD` handling.
3. Each helper exits within seconds. Each leaves a zombie, which holds a process-table slot even though it uses almost no memory or CPU.
4. After enough jobs, process creation starts failing. Monitoring shows low CPU and memory, but `ps` lists thousands of defunct entries all with the supervisor as parent.

The remedy is to reap: call `waitpid()` for each child you create, either in a loop driven by `SIGCHLD` with `WNOHANG`, or by tracking PIDs. Setting `SIGCHLD` to `SIG_IGN` would also stop the zombies, but at the price of never learning any child's status. Killing zombies does nothing; they are already dead, and only the parent's `wait` (or the parent's exit) removes them.

<details class="knowledge-check">
<summary>A launcher gets exit status 127 from a child. List two different causes and say how the launcher can distinguish them.</summary>

Either `exec` failed because the program was not found or not executable, in which case the child is still the launcher's copy and exited via its error path, or the program started and chose to exit with 127. The distinction must be reported out of band, for example through a close-on-exec pipe that carries `errno` only on exec failure, as in the example. A complete `errno` record proves exec failed; an empty pipe only means no failure was reported, so the launcher should say that and not claim the program started.

</details>

**Takeaway:** `fork` copies, `exec` replaces the program but keeps the PID and non-close-on-exec descriptors, and `wait` collects the status and releases the zombie. Reap every child, close descriptors you do not want inherited, and report exec failure through a channel the program's own exit code cannot mimic, remembering that silence on that channel is absence of a report, not proof of success.

## References

[^fork-book]: Remzi H. Arpaci-Dusseau and Andrea C. Arpaci-Dusseau, *Operating Systems: Three Easy Pieces*, supplied PDF (675 pages; mixed chapter versions, copyright 2014), ch. 5 "Interlude: Process API," footers read as version 0.91, chapter-local pp. 1-4 (PDF pp. 58-61). Return values of `fork()` in parent and child, the child not starting at `main()`, nondeterministic scheduling order, and `wait()`.
[^fork-man]: Linux man-pages 6.19, [fork(2)](https://man7.org/linux/man-pages/man2/fork.2.html), NOTES: Linux uses copy-on-write pages, so the cost is duplicating page tables and creating a task structure.
[^exec-book]: OSTEP ch. 5 (v0.91), chapter-local pp. 4-5 (PDF pp. 61-62), "The exec() System Call," with the six-variant note on chapter-local p. 4.
[^exec-man]: Linux man-pages 6.19, [execve(2)](https://man7.org/linux/man-pages/man2/execve.2.html), description: descriptors stay open unless close-on-exec; other threads are destroyed and pthreads objects are not preserved; signal dispositions. Linux behavior; POSIX specifies the common parts.
[^redirect]: OSTEP ch. 5 (v0.91), chapter-local pp. 6-7 (PDF pp. 63-64), "Why? Motivating the API": the shell uses the gap between `fork()` and `exec()` to close and reopen standard output for redirection.
[^zombie]: Linux man-pages 6.19, [wait(2)](https://man7.org/linux/man-pages/man2/wait.2.html), NOTES: zombies, the retained status, process-table slot exhaustion, adoption by init or a subreaper, and the `SIGCHLD` ignore/`SA_NOCLDWAIT` behavior (POSIX.1-2001: with `SIG_IGN` or `SA_NOCLDWAIT`, children do not become zombies and `wait()` fails with `ECHILD` after all children end; the man page notes that although the default disposition is "ignore", explicitly setting `SIG_IGN` is treated differently). The `WNOHANG` behaviour is from the same page's description of `waitpid()` options. OSTEP ch. 4 (v0.91), chapter-local p. 8 (PDF p. 53) also describes the zombie state.
[^fork-threads]: fork(2), "Note the following further points": after `fork()` in a multithreaded program the child may safely call only async-signal-safe functions until `execve()`. The advice about `posix_spawn()` is this lesson's engineering recommendation, not a statement from the man page; check the platform's documentation for what it guarantees.
