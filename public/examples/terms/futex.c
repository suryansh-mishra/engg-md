/*
 * Futex deep dive: a futex is compare-and-block on a user-space word.
 *
 * futex(2) is a Linux system call, so everything interesting below is behind
 * #ifdef __linux__. On other systems (including macOS) the program says so and
 * exits 0 without running anything: there is no portable futex to demonstrate
 * and Python or the C library on a Mac cannot stand in for one.
 *
 * Linux demonstrations (each bounded by a timeout, none can hang):
 *   1. FUTEX_WAIT returns EAGAIN at once if the word no longer holds the value
 *      the caller expected, and ETIMEDOUT if nobody wakes it.
 *   2. The "lost wakeup" schedule: the waiter decides to sleep, the word changes
 *      and a wake finds nobody asleep, and only then does the waiter call
 *      FUTEX_WAIT. The wait refuses to sleep (EAGAIN) because the check and the
 *      sleep are one atomic step in the kernel.
 *   3. A wake is not ownership: two consumers are woken for one token and
 *      exactly one wins it with a compare-and-swap; the other must keep waiting.
 *
 * Application code should use pthread mutexes and condition variables, which
 * glibc builds on futexes. This file shows the primitive, not a lock.
 *
 * Build (Linux): cc -std=c11 -Wall -Wextra -Werror -pthread futex.c -o futex
 */
#if defined(__linux__)
#define _GNU_SOURCE
#endif
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define DEADLINE_SECONDS 20

#if !defined(__linux__)

int main(void)
{
    puts("futex is a Linux system call and this platform has no equivalent here; nothing was run.");
    puts("UNSUPPORTED (exit 0)");
    return 0;
}

#else

#include <linux/futex.h>
#include <sys/syscall.h>

static int failures;

static void check(bool ok, const char *what)
{
    if (!ok) {
        printf("FAILED: %s\n", what);
        failures++;
    }
}

/* Every wait below is meant to end, but a bug must not hang the lab: fail fast. */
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

/* BEGIN FUTEX WRAPPERS */
_Static_assert(sizeof(atomic_uint) == 4, "a futex word is a 4-byte integer");

/* Sleep only if *word == expected. Returns 0 (woken, possibly spuriously) or an errno value. */
static int futex_wait(atomic_uint *word, unsigned expected, long timeout_ms)
{
    struct timespec rel = { timeout_ms / 1000, (timeout_ms % 1000) * 1000000L };  /* relative timeout */
    long r = syscall(SYS_futex, (uint32_t *)word, FUTEX_WAIT | FUTEX_PRIVATE_FLAG, expected, &rel, NULL, 0);
    return r == 0 ? 0 : errno;
}

/* Wake at most n sleepers; returns how many were woken. */
static long futex_wake(atomic_uint *word, int n)
{
    return syscall(SYS_futex, (uint32_t *)word, FUTEX_WAKE | FUTEX_PRIVATE_FLAG, n, NULL, NULL, 0);
}
/* END FUTEX WRAPPERS */

static long now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

struct gate {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    int count;
};

static void gate_init(struct gate *g)
{
    pthread_mutex_init(&g->lock, NULL);
    pthread_cond_init(&g->cond, NULL);
    g->count = 0;
}

static void gate_signal(struct gate *g)
{
    pthread_mutex_lock(&g->lock);
    g->count++;
    pthread_cond_broadcast(&g->cond);
    pthread_mutex_unlock(&g->lock);
}

static void gate_wait_for(struct gate *g, int n)
{
    pthread_mutex_lock(&g->lock);
    while (g->count < n)
        pthread_cond_wait(&g->cond, &g->lock);
    pthread_mutex_unlock(&g->lock);
}

/* ---- 2: the lost-wakeup schedule ---- */

static atomic_uint word2;
static struct gate decided, wake_done;
static int w2_result = -1;

static void *sleeper2(void *arg)
{
    (void)arg;
    unsigned seen = atomic_load(&word2);        /* reads 0: "not ready, so sleep" */
    gate_signal(&decided);
    gate_wait_for(&wake_done, 1);               /* the change and the wake happen in this gap */
    w2_result = futex_wait(&word2, seen, 1000); /* word is 1 now, so the kernel refuses to sleep */
    return NULL;
}

/* ---- 3: two woken, one token ---- */

static atomic_uint token;                       /* 1 means a token is available */
static atomic_int winners;
static int got[2];
static struct gate started;

static void *consumer(void *arg)
{
    int id = (int)(long)arg;
    long until = now_ms() + 300;
    gate_signal(&started);
    for (;;) {
        unsigned seen = atomic_load(&token);
        if (seen == 1) {
            unsigned one = 1;
            if (atomic_compare_exchange_strong(&token, &one, 0)) {
                got[id] = 1;
                atomic_fetch_add(&winners, 1);
                return NULL;
            }
            continue;                           /* someone else took it; look again */
        }
        long left = until - now_ms();
        if (left <= 0)
            return NULL;                        /* bounded: give up without a token */
        futex_wait(&token, 0, left);            /* any return, even 0, just means "look again" */
    }
}

int main(void)
{
    arm_deadline();

    atomic_uint w1 = 1;
    int stale = futex_wait(&w1, 0, 1000);       /* expected 0, but the word is 1 */
    int timed_out = futex_wait(&w1, 1, 50);     /* matches, nobody wakes us: bounded sleep */
    printf("1. expected 0 but the word was 1: %s at once; matching word with no waker: %s after 50 ms\n",
           stale == EAGAIN ? "EAGAIN" : "other result", timed_out == ETIMEDOUT ? "ETIMEDOUT" : "other result");
    check(stale == EAGAIN, "a changed word makes FUTEX_WAIT return EAGAIN");
    check(timed_out == ETIMEDOUT, "a matching word with no waker times out");

    gate_init(&decided);
    gate_init(&wake_done);
    pthread_t t;
    if (pthread_create(&t, NULL, sleeper2, NULL) != 0)
        exit(2);
    gate_wait_for(&decided, 1);
    atomic_store(&word2, 1);
    long woken = futex_wake(&word2, 1);         /* nobody is asleep yet */
    gate_signal(&wake_done);
    pthread_join(t, NULL);
    printf("2. the waiter had decided to sleep; the word changed and the wake found %ld sleepers; the waiter's FUTEX_WAIT then returned %s\n",
           woken, w2_result == EAGAIN ? "EAGAIN instead of sleeping for ever" : "something else");
    check(woken == 0, "the early wake had nobody to wake");
    check(w2_result == EAGAIN, "the wait must refuse to sleep on a changed word");

    gate_init(&started);
    pthread_t c0, c1;
    if (pthread_create(&c0, NULL, consumer, (void *)0L) != 0)
        exit(2);
    if (pthread_create(&c1, NULL, consumer, (void *)1L) != 0)
        exit(2);
    gate_wait_for(&started, 2);
    atomic_store(&token, 1);
    futex_wake(&token, 2);                      /* wake both for a single token */
    pthread_join(c0, NULL);
    pthread_join(c1, NULL);
    printf("3. two consumers woken for one token: winners = %d; the other re-checked, found no token and timed out\n",
           atomic_load(&winners));
    check(atomic_load(&winners) == 1, "exactly one consumer owns the token");
    check(got[0] + got[1] == 1, "the loser did not get the token");

    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}

#endif
