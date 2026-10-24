/*
 * Atomics, release/acquire publication, and what a CAS does not give you.
 *
 * Demo 1: a writer fills in a plain struct, then publishes a pointer with a
 *         release store. Readers load the pointer with an acquire load and
 *         may then read the plain fields without a data race.
 * Demo 2: a compare-and-swap loop keeps a running maximum across threads.
 * Demo 3: two individually atomic updates are not one atomic operation. A
 *         handshake makes an observer see the in-between state every time.
 *
 * Waits for another thread are bounded by a deadline, the CAS retry loop has a retry
 * cap, and all threads are joined. The program exits nonzero if any demo's
 * invariant fails.
 */
#define _POSIX_C_SOURCE 200809L
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define READERS 3
#define MAX_THREADS 4
#define VALUES_PER_THREAD 10000
#define WAIT_LIMIT_SECONDS 5
#define CAS_RETRY_LIMIT 1000000L

static void check(int code, const char *what)
{
    if (code != 0) {
        fprintf(stderr, "%s: %s\n", what, strerror(code));
        exit(1);
    }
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

/* Spin politely until the predicate holds, or give up after a deadline. */
#define SPIN_UNTIL(cond)                                                       \
    do {                                                                       \
        double deadline_ = now_seconds() + WAIT_LIMIT_SECONDS;                 \
        while (!(cond)) {                                                      \
            if (now_seconds() > deadline_) {                                   \
                fprintf(stderr, "timed out waiting for: %s\n", #cond);         \
                exit(1);                                                       \
            }                                                                  \
            sched_yield();                                                     \
        }                                                                      \
    } while (0)

/* ---- Demo 1: release/acquire publication of an immutable object ---- */

struct config {
    int version;
    int limits[4];
    char name[16];
};

static struct config storage;
static _Atomic(struct config *) published;
static int reader_ok[READERS];

static void *config_reader(void *arg)
{
    size_t id = (size_t)arg;
    struct config *c;
    SPIN_UNTIL((c = atomic_load_explicit(&published, memory_order_acquire)) != NULL);
    /* Plain reads. The acquire load that saw the pointer makes the writer's
     * earlier plain writes visible. */
    reader_ok[id] = c->version == 7 && c->limits[0] == 10 && c->limits[3] == 40 &&
                    strcmp(c->name, "prod") == 0;
    return NULL;
}

static int demo_publish(void)
{
    pthread_t readers[READERS];
    atomic_store_explicit(&published, NULL, memory_order_relaxed);
    for (size_t i = 0; i < READERS; i++)
        check(pthread_create(&readers[i], NULL, config_reader, (void *)i), "create");

    /* Fill in the object completely, then publish it once. */
    storage.version = 7;
    for (int i = 0; i < 4; i++)
        storage.limits[i] = 10 * (i + 1);
    strcpy(storage.name, "prod");
    atomic_store_explicit(&published, &storage, memory_order_release);

    int good = 0;
    for (int i = 0; i < READERS; i++) {
        check(pthread_join(readers[i], NULL), "join");
        good += reader_ok[i];
    }
    printf("demo 1: %d of %d readers saw a fully built config after the acquire load\n", good,
           READERS);
    return good == READERS ? 0 : 1;
}

/* ---- Demo 2: a CAS loop for a running maximum ---- */

static _Atomic long running_max;
static atomic_bool retry_cap_hit;

static long value_at(unsigned thread, unsigned i)
{
    unsigned x = (thread + 1) * 2654435761u + i * 40503u;
    x ^= x >> 13;
    x *= 1274126177u;
    return (long)(x % 1000003u);
}

static void *max_worker(void *arg)
{
    unsigned id = (unsigned)(size_t)arg;
    for (unsigned i = 0; i < VALUES_PER_THREAD; i++) {
        long v = value_at(id, i);
        long seen = atomic_load_explicit(&running_max, memory_order_relaxed);
        long failures = 0;
        /* On failure, `seen` is reloaded with the current value. A weak CAS can also fail
         * spuriously, so a failure does not always mean another thread succeeded. */
        while (v > seen && !atomic_compare_exchange_weak_explicit(
                               &running_max, &seen, v, memory_order_relaxed, memory_order_relaxed)) {
            if (++failures > CAS_RETRY_LIMIT) {
                atomic_store(&retry_cap_hit, true);
                return NULL;
            }
        }
    }
    return NULL;
}

static int demo_max(void)
{
    long expected = 0;
    for (unsigned t = 0; t < MAX_THREADS; t++)
        for (unsigned i = 0; i < VALUES_PER_THREAD; i++) {
            long v = value_at(t, i);
            if (v > expected)
                expected = v;
        }

    pthread_t threads[MAX_THREADS];
    atomic_store(&running_max, 0);
    atomic_store(&retry_cap_hit, false);
    for (size_t t = 0; t < MAX_THREADS; t++)
        check(pthread_create(&threads[t], NULL, max_worker, (void *)t), "create");
    for (int t = 0; t < MAX_THREADS; t++)
        check(pthread_join(threads[t], NULL), "join");
    long got = atomic_load(&running_max);
    bool capped = atomic_load(&retry_cap_hit);
    bool ok = got == expected && !capped;
    printf("demo 2: CAS maximum over %d values = %ld, serial maximum = %ld (%s)\n",
           MAX_THREADS * VALUES_PER_THREAD, got, expected,
           capped ? "RETRY CAP HIT" : ok ? "match" : "MISMATCH");
    return ok ? 0 : 1;
}

/* ---- Demo 3: two atomic operations are not one atomic operation ---- */

#define TOTAL 1000
static atomic_long account_a;
static atomic_long account_b;
static atomic_int stage;

static void *mover(void *arg)
{
    (void)arg;
    atomic_fetch_sub(&account_a, 10);
    atomic_store(&stage, 1);
    SPIN_UNTIL(atomic_load(&stage) == 2);
    atomic_fetch_add(&account_b, 10);
    return NULL;
}

static int demo_two_steps(void)
{
    pthread_t t;
    atomic_store(&account_a, TOTAL / 2);
    atomic_store(&account_b, TOTAL / 2);
    atomic_store(&stage, 0);
    check(pthread_create(&t, NULL, mover, NULL), "create");

    SPIN_UNTIL(atomic_load(&stage) == 1);
    long between = atomic_load(&account_a) + atomic_load(&account_b);
    atomic_store(&stage, 2);
    check(pthread_join(t, NULL), "join");
    long after = atomic_load(&account_a) + atomic_load(&account_b);
    /* Each update is atomic, so the forced observer sees the pair half-applied. */
    bool ok = between == TOTAL - 10 && after == TOTAL;
    printf("demo 3: both updates atomic, but the observer saw a+b = %ld in between (after: %ld)%s\n",
           between, after, ok ? "" : " UNEXPECTED");
    return ok ? 0 : 1;
}

int main(void)
{
    int failures = 0;
    failures += demo_publish();
    failures += demo_max();
    failures += demo_two_steps();
    if (failures != 0) {
        fprintf(stderr, "%d demo invariant(s) failed\n", failures);
    }
    return failures == 0 ? 0 : 1;
}
