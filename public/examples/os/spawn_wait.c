/*
 * Run a command with fork/execvp/waitpid and tell apart the outcomes:
 * the exec itself failed, the program exited with a status, a signal killed it,
 * or startup is uncertain.
 * A close-on-exec pipe carries the exec error back to the parent. End-of-file with
 * no bytes means only that NO exec error was reported: exec succeeded, or the child
 * died before it could report. The wait status is the only other evidence, and it
 * cannot always separate those cases. A partial record is reported as uncertain.
 *
 * Build: cc -std=c11 -Wall -Wextra spawn_wait.c -o spawn_wait
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

enum outcome { EXEC_FAILED, EXITED, SIGNALED, UNCERTAIN, RUN_ERROR };

struct result {
    enum outcome outcome;
    int value; /* errno, exit status, or signal number, depending on outcome */
};

/* Read until len bytes arrive or end-of-file. Returns bytes read, or -1 on error. */
static ssize_t read_full(int fd, void *buf, size_t len)
{
    size_t done = 0;
    while (done < len) {
        ssize_t n = read(fd, (char *)buf + done, len - done);
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            return -1;
        }
        if (n == 0) {
            break;
        }
        done += (size_t)n;
    }
    return (ssize_t)done;
}

/* Async-signal-safe: only write() and errno. Returns 0 only if every byte was written. */
static int write_full(int fd, const void *buf, size_t len)
{
    size_t done = 0;
    while (done < len) {
        ssize_t n = write(fd, (const char *)buf + done, len - done);
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            return -1;
        }
        if (n == 0) {
            return -1;
        }
        done += (size_t)n;
    }
    return 0;
}

static struct result run(char *const argv[])
{
    struct result res = { RUN_ERROR, 0 };
    int pipefd[2];

    if (pipe(pipefd) != 0) {
        res.value = errno;
        return res;
    }
    if (fcntl(pipefd[1], F_SETFD, FD_CLOEXEC) != 0) {
        res.value = errno;
        close(pipefd[0]);
        close(pipefd[1]);
        return res;
    }

    pid_t pid = fork();
    if (pid < 0) {
        res.value = errno;
        close(pipefd[0]);
        close(pipefd[1]);
        return res;
    }
    if (pid == 0) {
        /* Child: single-threaded copy, so ordinary calls are fine before exec. */
        close(pipefd[0]);
        execvp(argv[0], argv);
        int err = errno;
        /* If the record cannot be written, the parent sees a short record or none. */
        (void)write_full(pipefd[1], &err, sizeof err);
        _exit(127);
    }

    close(pipefd[1]);
    int child_errno = 0;
    ssize_t n = read_full(pipefd[0], &child_errno, sizeof child_errno);
    int read_errno = errno;
    close(pipefd[0]);

    int status;
    pid_t w;
    do {
        w = waitpid(pid, &status, 0); /* always reap, or the child stays a zombie */
    } while (w < 0 && errno == EINTR);
    if (w < 0) {
        res.value = errno;
        return res;
    }

    if (n < 0) {
        res.outcome = UNCERTAIN;
        res.value = read_errno;
    } else if (n == (ssize_t)sizeof child_errno) {
        res.outcome = EXEC_FAILED;
        res.value = child_errno;
    } else if (n > 0) {
        res.outcome = UNCERTAIN; /* truncated record: do not trust any of it */
        res.value = 0;
    } else if (WIFEXITED(status)) {
        res.outcome = EXITED;
        res.value = WEXITSTATUS(status);
    } else if (WIFSIGNALED(status)) {
        res.outcome = SIGNALED;
        res.value = WTERMSIG(status);
    }
    return res;
}

static void report(const char *label, char *const argv[])
{
    struct result r = run(argv);
    switch (r.outcome) {
    case EXEC_FAILED:
        printf("%-22s exec failed: %s\n", label, strerror(r.value));
        break;
    case EXITED:
        printf("%-22s no exec error reported; exited with status %d\n", label, r.value);
        break;
    case SIGNALED:
        printf("%-22s no exec error reported; killed by signal %d\n", label, r.value);
        break;
    case UNCERTAIN:
        printf("%-22s startup uncertain: error record unreadable or truncated\n", label);
        break;
    default:
        printf("%-22s could not run: %s\n", label, strerror(r.value));
    }
}

int main(void)
{
    char *const exits_7[] = { "sh", "-c", "exit 7", NULL };
    char *const missing[] = { "no-such-program-here", NULL };
    char *const self_kill[] = { "sh", "-c", "kill -TERM $$", NULL };

    fflush(stdout); /* avoid duplicating buffered output in children */
    report("sh -c 'exit 7'", exits_7);
    report("missing program", missing);
    report("shell kills itself", self_kill);
    return 0;
}
