/*
 * Spin lock versus mutex: correctness first, then a rough timing.
 *
 * Both locks protect an ordinary (non-atomic) counter. Correctness depends
 * on the lock providing mutual exclusion and acquire/release ordering, so
 * the final count must equal threads * iterations.
 *
 * The spin lock is a plain test-and-set loop built on C11 atomic_flag. It
 * is intentionally naive: no backoff, no sleeping, no fairness. Use it to
 * see how it behaves, not as production code.
 *
 * Timings depend on the CPU, the scheduler, and what else is running, so
 * treat them as a single observation. The oversubscribed case uses more
 * threads than CPUs, which is where a pure spin lock can waste time when a
 * lock holder is preempted.
 */
#define _POSIX_C_SOURCE 200809L
#define _DEFAULT_SOURCE   /* _SC_NPROCESSORS_ONLN is a common extension */
#define _DARWIN_C_SOURCE
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define ITERATIONS 20000

enum kind { SPIN, MUTEX };

static atomic_flag spin_flag = ATOMIC_FLAG_INIT;
static pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
static long counter; /* protected by whichever lock is in use */

static void check(int code, const char *what)
{
    if (code != 0) {
        fprintf(stderr, "%s: %s\n", what, strerror(code));
        exit(1);
    }
}

static void spin_lock(void)
{
    while (atomic_flag_test_and_set_explicit(&spin_flag, memory_order_acquire)) {
        /* spin */
    }
}

static void spin_unlock(void)
{
    atomic_flag_clear_explicit(&spin_flag, memory_order_release);
}

struct task {
    enum kind kind;
};

static void *worker(void *arg)
{
    const struct task *t = arg;
    for (int i = 0; i < ITERATIONS; i++) {
        if (t->kind == SPIN) {
            spin_lock();
            counter++;
            spin_unlock();
        } else {
            check(pthread_mutex_lock(&mutex), "mutex lock");
            counter++;
            check(pthread_mutex_unlock(&mutex), "mutex unlock");
        }
    }
    return NULL;
}

static double now_seconds(void)
{
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        perror("clock_gettime");
        exit(1);
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
}

static void run(const char *label, enum kind kind, int nthreads)
{
    pthread_t *threads = calloc((size_t)nthreads, sizeof(*threads));
    if (threads == NULL) {
        fprintf(stderr, "calloc failed\n");
        exit(1);
    }
    struct task task = {kind};
    counter = 0;

    double start = now_seconds();
    for (int i = 0; i < nthreads; i++)
        check(pthread_create(&threads[i], NULL, worker, &task), "pthread_create");
    for (int i = 0; i < nthreads; i++)
        check(pthread_join(threads[i], NULL), "pthread_join");
    double elapsed = now_seconds() - start;

    long expected = (long)nthreads * ITERATIONS;
    printf("%-6s %3d threads: count=%ld (%s) %.3f s\n", label, nthreads, counter,
           counter == expected ? "correct" : "WRONG", elapsed);
    free(threads);
    if (counter != expected)
        exit(1);
}

int main(void)
{
    long cpus = sysconf(_SC_NPROCESSORS_ONLN);
    if (cpus < 1)
        cpus = 1;
    int fits = cpus < 4 ? (int)cpus : 4;
    int oversubscribed = (int)(cpus * 2);

    printf("online CPUs: %ld, %d increments per thread\n", cpus, ITERATIONS);
    run("mutex", MUTEX, fits);
    run("spin", SPIN, fits);
    run("mutex", MUTEX, oversubscribed);
    run("spin", SPIN, oversubscribed);
    return 0;
}
