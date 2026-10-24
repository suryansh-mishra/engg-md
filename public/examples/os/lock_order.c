/*
 * Deadlock shape, lock ordering, and trylock backoff.
 *
 * Demo 1 builds the "hold one, want the other" state of a lock-order
 * deadlock, but uses pthread_mutex_trylock for the second lock, so the
 * program reports the cycle instead of hanging.
 * Demo 2 moves money between accounts, always locking the lower account
 * index first. Opposite-direction transfers cannot form a cycle.
 * Demo 3 locks in the dangerous source-then-destination order but uses
 * trylock and releases everything on failure, then retries after a pause.
 *
 * Every wait is bounded and every thread is joined.
 */
#define _POSIX_C_SOURCE 200809L
#include <pthread.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <errno.h>

#define ACCOUNTS 4
#define START_BALANCE 1000
#define TRANSFERS_PER_THREAD 5000
#define THREADS 4

struct account {
    pthread_mutex_t lock;
    long balance;
};

static struct account accounts[ACCOUNTS];

static void check(int code, const char *what)
{
    if (code != 0) {
        fprintf(stderr, "%s: %s\n", what, strerror(code));
        exit(1);
    }
}

static void reset_accounts(void)
{
    for (int i = 0; i < ACCOUNTS; i++)
        accounts[i].balance = START_BALANCE;
}

static long total_balance(void)
{
    long sum = 0;
    for (int i = 0; i < ACCOUNTS; i++)
        sum += accounts[i].balance;
    return sum;
}

/* ---- Demo 1: report the cycle with trylock ---- */

static pthread_mutex_t gate = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t gate_cv = PTHREAD_COND_INITIALIZER;
static int holding_first;
static int tried_second;
static pthread_mutex_t lock_a = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t lock_b = PTHREAD_MUTEX_INITIALIZER;

struct cycle_job {
    pthread_mutex_t *first;
    pthread_mutex_t *second;
    int second_result;
};

/* Wait until *counter reaches 2. The caller must not hold `gate`. */
static void arrive_and_wait(int *counter)
{
    check(pthread_mutex_lock(&gate), "lock gate");
    (*counter)++;
    if (*counter == 2)
        check(pthread_cond_broadcast(&gate_cv), "broadcast");
    while (*counter < 2)
        check(pthread_cond_wait(&gate_cv, &gate), "wait");
    check(pthread_mutex_unlock(&gate), "unlock gate");
}

static void *cycle_thread(void *arg)
{
    struct cycle_job *job = arg;
    check(pthread_mutex_lock(job->first), "lock first");
    arrive_and_wait(&holding_first);
    /* Both threads now hold their first lock. A blocking lock here would
     * wait forever, so probe with trylock. */
    job->second_result = pthread_mutex_trylock(job->second);
    arrive_and_wait(&tried_second);
    if (job->second_result == 0)
        check(pthread_mutex_unlock(job->second), "unlock second");
    check(pthread_mutex_unlock(job->first), "unlock first");
    return NULL;
}

static void demo_cycle(void)
{
    struct cycle_job one = {&lock_a, &lock_b, -1};
    struct cycle_job two = {&lock_b, &lock_a, -1};
    pthread_t t1, t2;
    check(pthread_create(&t1, NULL, cycle_thread, &one), "create");
    check(pthread_create(&t2, NULL, cycle_thread, &two), "create");
    check(pthread_join(t1, NULL), "join");
    check(pthread_join(t2, NULL), "join");
    printf("demo 1: thread 1 holds A and tries B -> %s; thread 2 holds B and tries A -> %s\n",
           one.second_result == EBUSY ? "EBUSY" : "got it",
           two.second_result == EBUSY ? "EBUSY" : "got it");
    printf("        %s\n", one.second_result == EBUSY && two.second_result == EBUSY
                               ? "each holds what the other wants: a blocking lock would deadlock"
                               : "unexpected: no cycle formed");
}

/* ---- Demo 2: ordered acquisition ---- */

static unsigned next_random(unsigned *state)
{
    *state = *state * 1664525u + 1013904223u;
    return *state >> 8;
}

static void transfer_ordered(int from, int to, long amount)
{
    int lo = from < to ? from : to;
    int hi = from < to ? to : from;
    check(pthread_mutex_lock(&accounts[lo].lock), "lock lo");
    check(pthread_mutex_lock(&accounts[hi].lock), "lock hi");
    accounts[from].balance -= amount;
    accounts[to].balance += amount;
    check(pthread_mutex_unlock(&accounts[hi].lock), "unlock hi");
    check(pthread_mutex_unlock(&accounts[lo].lock), "unlock lo");
}

static void *ordered_worker(void *arg)
{
    unsigned state = (unsigned)(size_t)arg + 1;
    for (int i = 0; i < TRANSFERS_PER_THREAD; i++) {
        int from = (int)(next_random(&state) % ACCOUNTS);
        int to = (int)(next_random(&state) % ACCOUNTS);
        if (from == to)
            continue;
        transfer_ordered(from, to, 1 + (long)(next_random(&state) % 5));
    }
    return NULL;
}

/* ---- Demo 3: trylock and back off ---- */

static long retries[THREADS];

static void transfer_backoff(int from, int to, long amount, long *retry_count)
{
    for (;;) {
        check(pthread_mutex_lock(&accounts[from].lock), "lock from");
        int rc = pthread_mutex_trylock(&accounts[to].lock);
        if (rc == 0) {
            accounts[from].balance -= amount;
            accounts[to].balance += amount;
            check(pthread_mutex_unlock(&accounts[to].lock), "unlock to");
            check(pthread_mutex_unlock(&accounts[from].lock), "unlock from");
            return;
        }
        if (rc != EBUSY)
            check(rc, "trylock");
        check(pthread_mutex_unlock(&accounts[from].lock), "unlock from");
        (*retry_count)++;
        /* A pause that differs per thread and per attempt breaks lockstep
         * retries between threads. */
        struct timespec pause = {0, 1000L * (1 + (long)(*retry_count % 7))};
        nanosleep(&pause, NULL);
    }
}

static void *backoff_worker(void *arg)
{
    size_t id = (size_t)arg;
    /* Even threads send 0 -> 1, odd threads send 1 -> 0: opposite orders. */
    int from = (id % 2 == 0) ? 0 : 1;
    int to = 1 - from;
    for (int i = 0; i < TRANSFERS_PER_THREAD; i++)
        transfer_backoff(from, to, 1, &retries[id]);
    return NULL;
}

static void run_workers(void *(*fn)(void *))
{
    pthread_t threads[THREADS];
    for (size_t i = 0; i < THREADS; i++)
        check(pthread_create(&threads[i], NULL, fn, (void *)i), "create");
    for (int i = 0; i < THREADS; i++)
        check(pthread_join(threads[i], NULL), "join");
}

int main(void)
{
    for (int i = 0; i < ACCOUNTS; i++)
        check(pthread_mutex_init(&accounts[i].lock, NULL), "mutex init");

    demo_cycle();

    reset_accounts();
    run_workers(ordered_worker);
    long total = total_balance();
    bool ordered_ok = total == ACCOUNTS * START_BALANCE;
    printf("demo 2: ordered locking, %d threads x %d transfers: total %ld (expected %d) %s\n",
           THREADS, TRANSFERS_PER_THREAD, total, ACCOUNTS * START_BALANCE,
           total == ACCOUNTS * START_BALANCE ? "OK" : "WRONG");

    reset_accounts();
    run_workers(backoff_worker);
    total = total_balance();
    long retried = 0;
    for (int i = 0; i < THREADS; i++)
        retried += retries[i];
    printf("demo 3: trylock backoff, %d threads x %d transfers: total %ld %s, finished (retries %s)\n",
           THREADS, TRANSFERS_PER_THREAD, total,
           total == ACCOUNTS * START_BALANCE ? "OK" : "WRONG",
           retried > 0 ? "occurred" : "did not occur");

    for (int i = 0; i < ACCOUNTS; i++)
        check(pthread_mutex_destroy(&accounts[i].lock), "mutex destroy");
    return ordered_ok && total == ACCOUNTS * START_BALANCE ? 0 : 1;
}
