/*
 * System call deep dive: where the call really happens and what it returns.
 *
 * 1. Library call versus system call: stdio buffers in user space, so 100
 *    fwrite calls reach the pipe as one write at fflush. The number of bytes
 *    sitting in the pipe (FIONREAD) shows when the kernel was actually entered.
 * 2. Cost per entry: the same bytes through many small write calls and through
 *    a few batched ones. Only the call counts are exact; times are reported.
 * 3. Return values: a successful write may be short, a nonblocking one may
 *    fail with EAGAIN, and a failing call returns -1 with errno set.
 * 4. A mode switch is not a task switch: a write/read pair on one thread
 *    versus the same pair bounced between two threads that must take turns.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror -pthread system-call.c -o system-call
 */
#if defined(__linux__)
#define _GNU_SOURCE
#elif defined(__APPLE__)
#define _DARWIN_C_SOURCE
#endif
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

#define DEADLINE_SECONDS 20

static int failures;

/* The thread ping-pong in experiment 4 waits on another thread: fail fast rather than hang. */
static void on_deadline(int sig)
{
    static const char msg[] = "FAILED: overall deadline exceeded\n";
    (void)sig;
    ssize_t n = write(2, msg, sizeof msg - 1);
    (void)n;
    _exit(3);
}

static void arm_deadline(void)
{
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = on_deadline;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGALRM, &sa, NULL);
    alarm(DEADLINE_SECONDS);
}

/* Write all len bytes, retrying after short counts. -1 with errno on error or no progress. */
static int write_all(int fd, const char *p, size_t len)
{
    size_t done = 0;
    while (done < len) {
        ssize_t n = write(fd, p + done, len - done);
        if (n < 0 && errno == EINTR)
            continue;
        if (n < 0)
            return -1;
        if (n == 0) {               /* no progress: retrying would spin forever */
            errno = EIO;
            return -1;
        }
        done += (size_t)n;
    }
    return 0;
}

static void check(bool ok, const char *what)
{
    if (!ok) {
        printf("FAILED: %s\n", what);
        failures++;
    }
}

static double now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1e6;
}

static int pending(int read_fd)
{
    int n = -1;
    if (ioctl(read_fd, FIONREAD, &n) != 0)
        return -1;
    return n;
}

static void experiment_library_vs_syscall(void)
{
    int fds[2];
    if (pipe(fds) != 0)
        return;
    FILE *out = fdopen(fds[1], "w");
    static char buf[4096];
    setvbuf(out, buf, _IOFBF, sizeof buf);

    for (int i = 0; i < 100; i++)
        fputc('s', out);                      /* 100 library calls, no kernel entry yet */
    int before_flush = pending(fds[0]);
    fflush(out);                              /* the one write(2) */
    int after_flush = pending(fds[0]);

    int direct_total = 0;
    for (int i = 0; i < 100; i++)
        direct_total += write(fds[1], "d", 1) == 1 ? 1 : 0;   /* 100 real entries */
    int after_direct = pending(fds[0]);

    printf("1. bytes in the pipe: after 100 fputc %d; after fflush %d; after 100 write(1 byte) %d\n",
           before_flush, after_flush, after_direct);
    check(before_flush == 0, "buffered fputc must not reach the kernel yet");
    check(after_flush == 100, "fflush delivers the buffered bytes");
    check(direct_total == 100 && after_direct == 200, "each write(2) delivers immediately");
    fclose(out);
    close(fds[0]);
}

static void experiment_batching(void)
{
    enum { BYTES = 200000, CHUNK = 4096 };
    int fd = open("/dev/null", O_WRONLY);
    if (fd < 0)
        return;
    static char chunk[CHUNK];
    memset(chunk, 'x', sizeof chunk);

    long calls_small = 0, calls_batched = 0;
    double t0 = now_ms();
    for (int i = 0; i < BYTES; i++)
        calls_small += write(fd, "x", 1) == 1;
    double t1 = now_ms();
    for (int sent = 0; sent < BYTES; sent += CHUNK) {
        int n = BYTES - sent < CHUNK ? BYTES - sent : CHUNK;
        calls_batched += write(fd, chunk, (size_t)n) == n;
    }
    double t2 = now_ms();
    close(fd);
    printf("2. %d bytes: %ld write calls in %.1f ms, or %ld calls in %.2f ms when batched\n",
           BYTES, calls_small, t1 - t0, calls_batched, t2 - t1);
    check(calls_small == BYTES && calls_batched == (BYTES + CHUNK - 1) / CHUNK, "call counts");
    check(t2 - t1 < t1 - t0, "batching should be faster than one call per byte");
}

static void experiment_return_values(void)
{
    int fds[2];
    if (pipe(fds) != 0)
        return;
    fcntl(fds[1], F_SETFL, fcntl(fds[1], F_GETFL) | O_NONBLOCK);
    static char big[1 << 20];
    memset(big, 'b', sizeof big);

    ssize_t first = write(fds[1], big, sizeof big);
    errno = 0;
    ssize_t second = write(fds[1], big, sizeof big);
    int second_errno = errno;
    errno = 0;
    ssize_t bad = write(-1, "x", 1);
    int bad_errno = errno;
    printf("3. write of %zu bytes to a nonblocking pipe returned %zd (short); next write returned %zd, errno %s; write(-1) errno %s\n",
           sizeof big, first, second, second_errno == EAGAIN ? "EAGAIN" : strerror(second_errno),
           bad_errno == EBADF ? "EBADF" : strerror(bad_errno));
    check(first > 0 && (size_t)first < sizeof big, "a nonblocking write can succeed with fewer bytes");
    check(second == -1 && second_errno == EAGAIN, "a full pipe reports EAGAIN, not zero");
    check(bad == -1 && bad_errno == EBADF, "failure is -1 plus errno");
    errno = 0;
    check(write_all(fds[1], big, sizeof big) == -1 && errno == EAGAIN, "write_all reports the error instead of looping");
    close(fds[0]);
    close(fds[1]);
}

/* ---- 4. same number of calls, with and without a task switch ---- */

enum { ROUNDS = 20000 };
static int ping[2], pong[2];

static void *echo_thread(void *arg)
{
    (void)arg;
    char c;
    for (int i = 0; i < ROUNDS; i++) {
        if (read(ping[0], &c, 1) != 1 || write(pong[1], &c, 1) != 1)
            break;
    }
    return NULL;
}

static void experiment_mode_vs_task_switch(void)
{
    int own[2];
    if (pipe(own) != 0 || pipe(ping) != 0 || pipe(pong) != 0)
        return;
    char c = 'p';

    double t0 = now_ms();
    for (int i = 0; i < ROUNDS; i++) {          /* 2 calls per round, one thread, nobody else to run */
        if (write(own[1], &c, 1) != 1 || read(own[0], &c, 1) != 1)
            return;
    }
    double t1 = now_ms();

    pthread_t t;
    if (pthread_create(&t, NULL, echo_thread, NULL) != 0)
        return;
    double t2 = now_ms();
    for (int i = 0; i < ROUNDS; i++) {          /* 4 calls per round; each read must wait for the other thread */
        if (write(ping[1], &c, 1) != 1 || read(pong[0], &c, 1) != 1)
            return;
    }
    double t3 = now_ms();
    pthread_join(t, NULL);

    double alone = (t1 - t0) * 1000.0 / (2.0 * ROUNDS), shared = (t3 - t2) * 1000.0 / (4.0 * ROUNDS);
    printf("4. microseconds per call: %.2f when one thread makes the calls, %.2f when two threads take turns\n",
           alone, shared);
}

int main(void)
{
    arm_deadline();
    experiment_library_vs_syscall();
    experiment_batching();
    experiment_return_values();
    experiment_mode_vs_task_switch();
    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}
