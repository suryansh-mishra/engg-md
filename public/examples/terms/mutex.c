/*
 * Mutex deep dive: a mutex protects an invariant, not a variable.
 *
 * Invariant: balance_a + balance_b == TOTAL. A transfer needs two writes.
 *
 * A. One mutex per variable. Every access is locked, so there is no data
 *    race, yet an auditor that runs between the two writes sees TOTAL - 30.
 * B. One mutex for the pair. While the transfer is between its writes the
 *    auditor cannot get in (trylock reports EBUSY), then sees TOTAL.
 * C. Ownership: an error-checking mutex rejects a relock by the owner
 *    (EDEADLK) and an unlock by another thread (EPERM). For a default mutex
 *    POSIX leaves both undefined or maps them to one of the standard types,
 *    so this program never does them to one.
 *
 * Gates (a mutex and condition variable) force each schedule, so the output
 * is the same on every run. The transfer waits for the auditor while holding
 * the lock only to make the schedule repeatable; do not do that in real code.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror -pthread mutex.c -o mutex
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define TOTAL 100
#define AMOUNT 30
#define DEADLINE_SECONDS 20

static int failures;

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

static void check(bool ok, const char *what)
{
    if (!ok) {
        printf("FAILED: %s\n", what);
        failures++;
    }
}

struct gate {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    bool open;
};

static void gate_init(struct gate *g)
{
    pthread_mutex_init(&g->lock, NULL);
    pthread_cond_init(&g->cond, NULL);
    g->open = false;
}

static void gate_open(struct gate *g)
{
    pthread_mutex_lock(&g->lock);
    g->open = true;
    pthread_cond_broadcast(&g->cond);
    pthread_mutex_unlock(&g->lock);
}

static void gate_wait(struct gate *g)
{
    pthread_mutex_lock(&g->lock);
    while (!g->open)
        pthread_cond_wait(&g->cond, &g->lock);
    pthread_mutex_unlock(&g->lock);
}

static struct {
    int a, b;
    pthread_mutex_t a_lock, b_lock, pair_lock;
    struct gate mid, audited;
    int seen_total;
    int trylock_result;
} S;

static void reset(void)
{
    static bool initialized;
    if (initialized) {
        pthread_mutex_destroy(&S.a_lock);
        pthread_mutex_destroy(&S.b_lock);
        pthread_mutex_destroy(&S.pair_lock);
    }
    initialized = true;
    S.a = TOTAL;
    S.b = 0;
    pthread_mutex_init(&S.a_lock, NULL);
    pthread_mutex_init(&S.b_lock, NULL);
    pthread_mutex_init(&S.pair_lock, NULL);
    gate_init(&S.mid);
    gate_init(&S.audited);
    S.seen_total = -1;
    S.trylock_result = -1;
}

/* ---- A: per-variable locks ---- */

static void *transfer_split(void *arg)
{
    (void)arg;
    pthread_mutex_lock(&S.a_lock);
    S.a -= AMOUNT;
    pthread_mutex_unlock(&S.a_lock);
    gate_open(&S.mid);                 /* the invariant is broken here, and no lock is held */
    gate_wait(&S.audited);
    pthread_mutex_lock(&S.b_lock);
    S.b += AMOUNT;
    pthread_mutex_unlock(&S.b_lock);
    return NULL;
}

static void *audit_split(void *arg)
{
    (void)arg;
    gate_wait(&S.mid);
    pthread_mutex_lock(&S.a_lock);
    int a = S.a;
    pthread_mutex_unlock(&S.a_lock);
    pthread_mutex_lock(&S.b_lock);
    int b = S.b;
    pthread_mutex_unlock(&S.b_lock);
    S.seen_total = a + b;
    gate_open(&S.audited);
    return NULL;
}

/* ---- B: one lock for the pair ---- */

static void *transfer_pair(void *arg)
{
    (void)arg;
    pthread_mutex_lock(&S.pair_lock);
    S.a -= AMOUNT;
    gate_open(&S.mid);                 /* broken invariant, but the lock is held */
    gate_wait(&S.audited);
    S.b += AMOUNT;
    pthread_mutex_unlock(&S.pair_lock);
    return NULL;
}

static void *audit_pair(void *arg)
{
    (void)arg;
    gate_wait(&S.mid);
    S.trylock_result = pthread_mutex_trylock(&S.pair_lock);
    if (S.trylock_result == 0)
        pthread_mutex_unlock(&S.pair_lock);
    gate_open(&S.audited);
    pthread_mutex_lock(&S.pair_lock);  /* waits until the transfer has finished both writes */
    S.seen_total = S.a + S.b;
    pthread_mutex_unlock(&S.pair_lock);
    return NULL;
}

static void run_pair_of_threads(void *(*first)(void *), void *(*second)(void *))
{
    pthread_t t1, t2;
    if (pthread_create(&t1, NULL, first, NULL) != 0)
        exit(2);
    if (pthread_create(&t2, NULL, second, NULL) != 0)
        exit(2);
    pthread_join(t1, NULL);
    pthread_join(t2, NULL);
}

/* ---- C: ownership ---- */

static pthread_mutex_t checked;
static int foreign_unlock_result;

static void *foreign_unlock(void *arg)
{
    (void)arg;
    foreign_unlock_result = pthread_mutex_unlock(&checked);
    return NULL;
}

int main(void)
{
    arm_deadline();
    reset();
    run_pair_of_threads(transfer_split, audit_split);
    printf("A. separate locks per variable: auditor saw a+b = %d (invariant says %d); final a+b = %d\n",
           S.seen_total, TOTAL, S.a + S.b);
    check(S.seen_total == TOTAL - AMOUNT, "per-variable locks expose the intermediate state");
    check(S.a + S.b == TOTAL, "the transfer itself completes");

    reset();
    run_pair_of_threads(transfer_pair, audit_pair);
    printf("B. one lock for the pair: mid-transfer trylock %s; auditor saw a+b = %d\n",
           S.trylock_result == EBUSY ? "returned EBUSY" : "did not return EBUSY", S.seen_total);
    check(S.trylock_result == EBUSY, "the pair lock is held mid-transfer");
    check(S.seen_total == TOTAL, "auditor sees only consistent states");

    pthread_mutexattr_t attr;
    pthread_mutexattr_init(&attr);
    pthread_mutexattr_settype(&attr, PTHREAD_MUTEX_ERRORCHECK);
    pthread_mutex_init(&checked, &attr);
    pthread_mutexattr_destroy(&attr);
    pthread_mutex_lock(&checked);
    int relock = pthread_mutex_lock(&checked);
    pthread_t t;
    pthread_create(&t, NULL, foreign_unlock, NULL);
    pthread_join(t, NULL);
    int owner_unlock = pthread_mutex_unlock(&checked);
    printf("C. error-checking mutex: relock by owner %s; unlock by another thread %s; unlock by owner %s\n",
           relock == EDEADLK ? "EDEADLK" : "other", foreign_unlock_result == EPERM ? "EPERM" : "other",
           owner_unlock == 0 ? "ok" : "failed");
    check(relock == EDEADLK, "relock by the owner is reported");
    check(foreign_unlock_result == EPERM, "unlock by a non-owner is reported");
    check(owner_unlock == 0, "the owner can still unlock");

    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}
