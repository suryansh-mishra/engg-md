/*
 * Atomic operation deep dive: all-or-nothing for one step, nothing more.
 *
 *   1. Lock-freedom is a property of the type and the platform, so ask.
 *   2. An atomic load and an atomic store are each indivisible, but "load, add,
 *      store" is three steps: both threads load 0 and the final value is 1.
 *      atomic_fetch_add is one read-modify-write step and gives 2.
 *   3. Every step atomic, rule still broken: check "balance >= 10", then
 *      subtract. Both threads check before either subtracts, and the balance
 *      goes negative. A compare-and-swap loop makes the check and the update
 *      one step.
 *   4. A weak compare-and-swap may fail even when the values match, so it lives
 *      in a retry loop. The loop here is bounded.
 *   5. Release/acquire: a plain payload is published by a release store to a
 *      flag. The reader sees it only after an acquire load reads that flag
 *      value. The reader spins with a deadline instead of using a lock, so the
 *      ordering is the only thing connecting the two threads.
 *   6. Ownership by exchange: two threads race to take a heap object from a
 *      slot with atomic_exchange(slot, NULL). Exactly one gets the pointer and
 *      frees it. The program never reads a pointer it may not own.
 *
 * What is NOT run, because it would be undefined behavior: a relaxed flag in 5
 * (a data race on the payload) and reading a refcount inside a block that
 * another thread may free. The article explains both.
 *
 * Gates (mutex plus condition variable) fix the schedules in 2 and 3.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror -pthread atomic-operation.c -o atomic-operation
 */
#define _POSIX_C_SOURCE 200809L
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define DEADLINE_SECONDS 20
#define SPIN_LIMIT_MS 5000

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

static long now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

/* A two-party barrier built from a mutex and a condition variable. */
struct barrier2 {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    int arrived;
};

static void barrier2_init(struct barrier2 *b)
{
    pthread_mutex_init(&b->lock, NULL);
    pthread_cond_init(&b->cond, NULL);
    b->arrived = 0;
}

static void barrier2_wait(struct barrier2 *b)
{
    pthread_mutex_lock(&b->lock);
    b->arrived++;
    if (b->arrived == 2)
        pthread_cond_broadcast(&b->cond);
    while (b->arrived < 2)
        pthread_cond_wait(&b->cond, &b->lock);
    pthread_mutex_unlock(&b->lock);
}

static void run_two(void *(*fn)(void *))
{
    pthread_t t[2];
    for (long i = 0; i < 2; i++)
        if (pthread_create(&t[i], NULL, fn, (void *)i) != 0)
            exit(2);
    for (int i = 0; i < 2; i++)
        pthread_join(t[i], NULL);
}

/* ---- 2: load/store versus fetch_add ---- */

static struct barrier2 loaded;
static atomic_int counter;

static void *load_add_store(void *arg)
{
    (void)arg;
    int seen = atomic_load(&counter);   /* step 1 */
    barrier2_wait(&loaded);             /* both threads now hold a stale 0 */
    atomic_store(&counter, seen + 1);   /* step 3: each store is atomic, the sequence is not */
    return NULL;
}

static void *single_rmw(void *arg)
{
    (void)arg;
    barrier2_wait(&loaded);
    atomic_fetch_add(&counter, 1);      /* one indivisible read-modify-write */
    return NULL;
}

/* ---- 3: every step atomic, rule broken ---- */

static struct barrier2 checked;
static atomic_int balance;

static void *check_then_subtract(void *arg)
{
    (void)arg;
    bool can_pay = atomic_load(&balance) >= 10;   /* the rule: never go below zero */
    barrier2_wait(&checked);                      /* both threads checked a 10 */
    if (can_pay)
        atomic_fetch_sub(&balance, 10);
    return NULL;
}

static atomic_int cas_paid;

static void *cas_subtract(void *arg)
{
    (void)arg;
    barrier2_wait(&checked);
    int seen = atomic_load(&balance);
    while (seen >= 10) {
        if (atomic_compare_exchange_weak(&balance, &seen, seen - 10)) {
            atomic_fetch_add(&cas_paid, 1);       /* check and update were one step */
            break;
        }                                         /* on failure, seen holds the fresh value */
    }
    return NULL;
}

/* ---- 4: weak CAS retry loop ---- */

#define CAS_INCREMENTS 20000
static atomic_long cas_total;
static atomic_bool cas_overran;

static void *cas_incrementer(void *arg)
{
    (void)arg;
    for (int i = 0; i < CAS_INCREMENTS; i++) {
        long seen = atomic_load(&cas_total);
        int attempts = 0;
        while (!atomic_compare_exchange_weak(&cas_total, &seen, seen + 1)) {
            if (++attempts > 1000000) {          /* the progress assumption is checked, not trusted */
                atomic_store(&cas_overran, true);
                return NULL;
            }
        }
    }
    return NULL;
}

/* ---- 5: release/acquire publication ---- */

struct payload {
    int a, b, c;
};
static struct payload shared;                    /* plain object: ordering is its only protection */
static atomic_int published;
static struct payload seen_payload;
static bool saw_flag;

static void *publisher(void *arg)
{
    (void)arg;
    shared.a = 7;
    shared.b = 8;
    shared.c = 9;
    atomic_store_explicit(&published, 1, memory_order_release);
    return NULL;
}

static void *reader(void *arg)
{
    (void)arg;
    long give_up = now_ms() + SPIN_LIMIT_MS;
    while (atomic_load_explicit(&published, memory_order_acquire) != 1) {
        if (now_ms() > give_up)
            return NULL;
    }
    saw_flag = true;
    seen_payload = shared;                       /* safe only because the acquire load saw the release store */
    return NULL;
}

/* ---- 6: ownership handoff by exchange ---- */

static _Atomic(struct payload *) slot;
static atomic_int took, freed;
static struct barrier2 both_ready;

static void *taker(void *arg)
{
    (void)arg;
    barrier2_wait(&both_ready);
    struct payload *mine = atomic_exchange(&slot, NULL);
    if (mine) {                                  /* only one thread can receive non-NULL */
        atomic_fetch_add(&took, 1);
        free(mine);
        atomic_fetch_add(&freed, 1);
    }
    return NULL;
}

int main(void)
{
    arm_deadline();

    atomic_int small;
    atomic_llong wide;
    _Atomic(void *) ptr;
    printf("1. lock-free here (the answer depends on type and platform): int %s, long long %s, pointer %s; ATOMIC_LLONG_LOCK_FREE = %d\n",
           atomic_is_lock_free(&small) ? "yes" : "no", atomic_is_lock_free(&wide) ? "yes" : "no",
           atomic_is_lock_free(&ptr) ? "yes" : "no", ATOMIC_LLONG_LOCK_FREE);

    barrier2_init(&loaded);
    atomic_init(&counter, 0);
    run_two(load_add_store);
    int lost = atomic_load(&counter);
    barrier2_init(&loaded);
    atomic_store(&counter, 0);
    run_two(single_rmw);
    int whole = atomic_load(&counter);
    printf("2. two increments: atomic load then store gives %d; atomic_fetch_add gives %d\n", lost, whole);
    check(lost == 1, "load-then-store loses one of two updates under this schedule");
    check(whole == 2, "fetch_add does not lose updates");

    barrier2_init(&checked);
    atomic_store(&balance, 10);
    run_two(check_then_subtract);
    int overdrawn = atomic_load(&balance);
    barrier2_init(&checked);
    atomic_store(&balance, 10);
    atomic_store(&cas_paid, 0);
    run_two(cas_subtract);
    int guarded = atomic_load(&balance);
    printf("3. balance 10, two withdrawals of 10: atomic check then atomic subtract ends at %d; CAS loop ends at %d (%d paid)\n",
           overdrawn, guarded, atomic_load(&cas_paid));
    check(overdrawn == -10, "separate atomic steps overdraw the balance");
    check(guarded == 0 && atomic_load(&cas_paid) == 1, "a CAS loop pays exactly once");

    atomic_store(&cas_total, 0);
    run_two(cas_incrementer);
    printf("4. weak CAS retry loop, 2 x %d increments: total = %ld%s\n", CAS_INCREMENTS, atomic_load(&cas_total),
           atomic_load(&cas_total) == 2L * CAS_INCREMENTS ? " (as expected)" : " (WRONG)");
    check(!atomic_load(&cas_overran), "the retry loop stayed within its bound");
    check(atomic_load(&cas_total) == 2L * CAS_INCREMENTS, "every increment was counted");

    pthread_t pub, rd;
    if (pthread_create(&rd, NULL, reader, NULL) != 0)
        exit(2);
    if (pthread_create(&pub, NULL, publisher, NULL) != 0)
        exit(2);
    pthread_join(pub, NULL);
    pthread_join(rd, NULL);
    printf("5. release store / acquire load: reader %s the flag and then read payload %d %d %d\n",
           saw_flag ? "saw" : "did not see", seen_payload.a, seen_payload.b, seen_payload.c);
    check(saw_flag && seen_payload.a == 7 && seen_payload.b == 8 && seen_payload.c == 9,
          "the payload is complete once the acquire load sees the flag");

    struct payload *obj = malloc(sizeof *obj);
    if (!obj)
        exit(2);
    atomic_store(&slot, obj);
    barrier2_init(&both_ready);
    run_two(taker);
    printf("6. two threads exchange(slot, NULL): took the object = %d, freed it = %d, slot now %s\n", atomic_load(&took),
           atomic_load(&freed), atomic_load(&slot) == NULL ? "empty" : "not empty");
    check(atomic_load(&took) == 1 && atomic_load(&freed) == 1, "exactly one thread owns and frees the object");

    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}
