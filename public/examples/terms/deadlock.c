/*
 * Deadlock deep dive: find the cycle, release your own resources, order the locks.
 *
 * A raw mutex cannot tell you who is waiting for whom, so this program uses a
 * tiny lock manager that records each resource's owner and each thread's wait.
 * 1. T1 holds A and wants B; T2 holds B and wants A. The manager walks the
 *    wait-for graph, finds the cycle, and returns EDEADLK to the second
 *    requester instead of letting it sleep. That thread releases its OWN lock
 *    and retries, so both finish.
 * 2. A timeout is a guess, not proof: a slow (not stuck) owner makes a timed
 *    request fail although there is no cycle, and a timeout cannot make the
 *    owner let go: releasing someone else's lock is refused with EPERM.
 * 3. Two threads that each hold one real mutex and use trylock on the other,
 *    then release and retry in lockstep, never make progress. Back-off alone
 *    does not guarantee progress. The rounds are bounded.
 * 4. The fix that needs no detector: every thread takes the locks in one global
 *    order.
 *
 * Barriers and gates force every schedule, so there are no sleeps and the
 * output is the same on every run. Nothing here can block forever: waits are
 * either ended by the program's own schedule or by a 20 s deadline.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror -pthread deadlock.c -o deadlock
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define DEADLINE_SECONDS 20
#define ROUNDS 3
#define TIMEOUT_MS 50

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

static void must(int rc, const char *what)
{
    if (rc != 0) {
        fprintf(stderr, "%s: %s\n", what, strerror(rc));
        exit(2);
    }
}

static void spawn(pthread_t *t, void *(*fn)(void *), void *arg)
{
    must(pthread_create(t, NULL, fn, arg), "pthread_create");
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

struct barrier2 {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    int arrived;
    unsigned generation;
};

static void barrier2_init(struct barrier2 *b)
{
    pthread_mutex_init(&b->lock, NULL);
    pthread_cond_init(&b->cond, NULL);
    b->arrived = 0;
    b->generation = 0;
}

static void barrier2_wait(struct barrier2 *b)
{
    pthread_mutex_lock(&b->lock);
    unsigned gen = b->generation;
    if (++b->arrived == 2) {
        b->arrived = 0;
        b->generation++;
        pthread_cond_broadcast(&b->cond);
    } else {
        while (gen == b->generation)
            pthread_cond_wait(&b->cond, &b->lock);
    }
    pthread_mutex_unlock(&b->lock);
}

/* ---- a lock manager that knows owners and waits ---- */

#define NRES 2          /* resources A=0, B=1 */
#define NTHREADS 2      /* threads 0 and 1 */
#define FREE (-1)

struct manager {
    pthread_mutex_t lock;
    pthread_cond_t changed;
    int owner[NRES];        /* thread holding the resource, or FREE */
    int wants[NTHREADS];    /* resource the thread is waiting for, or FREE */
};

static void manager_init(struct manager *m)
{
    pthread_mutex_init(&m->lock, NULL);
    pthread_cond_init(&m->changed, NULL);
    for (int i = 0; i < NRES; i++)
        m->owner[i] = FREE;
    for (int i = 0; i < NTHREADS; i++)
        m->wants[i] = FREE;
}

/* Would waiting for `res` close a cycle back to `tid`? Caller holds m->lock. */
static bool closes_cycle(const struct manager *m, int tid, int res)
{
    int cur = res;
    for (int step = 0; step <= NTHREADS; step++) {
        int holder = m->owner[cur];
        if (holder == FREE)
            return false;
        if (holder == tid)
            return true;
        cur = m->wants[holder];
        if (cur == FREE)
            return false;
    }
    return false;
}

static struct timespec deadline_after_ms(int ms)
{
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    ts.tv_sec += ms / 1000;
    ts.tv_nsec += (long)(ms % 1000) * 1000000L;
    if (ts.tv_nsec >= 1000000000L) {
        ts.tv_sec++;
        ts.tv_nsec -= 1000000000L;
    }
    return ts;
}

/* Returns 0, EDEADLK (would wait in a cycle), or ETIMEDOUT. timeout_ms < 0 waits. */
static int acquire(struct manager *m, int tid, int res, int timeout_ms)
{
    int rc = 0;
    struct timespec until = deadline_after_ms(timeout_ms < 0 ? 0 : timeout_ms);

    pthread_mutex_lock(&m->lock);
    while (m->owner[res] != FREE) {
        if (closes_cycle(m, tid, res)) {
            rc = EDEADLK;
            break;
        }
        m->wants[tid] = res;
        pthread_cond_broadcast(&m->changed);
        if (timeout_ms < 0) {
            pthread_cond_wait(&m->changed, &m->lock);
        } else if (pthread_cond_timedwait(&m->changed, &m->lock, &until) == ETIMEDOUT) {
            rc = ETIMEDOUT;
            break;
        }
    }
    m->wants[tid] = FREE;
    if (rc == 0)
        m->owner[res] = tid;
    pthread_cond_broadcast(&m->changed);
    pthread_mutex_unlock(&m->lock);
    return rc;
}

/* Only the owner may release. Returns 0 or EPERM. */
static int release(struct manager *m, int tid, int res)
{
    int rc = 0;
    pthread_mutex_lock(&m->lock);
    if (m->owner[res] == tid) {
        m->owner[res] = FREE;
        pthread_cond_broadcast(&m->changed);
    } else {
        rc = EPERM;
    }
    pthread_mutex_unlock(&m->lock);
    return rc;
}

static void wait_until_waiting(struct manager *m, int tid)
{
    pthread_mutex_lock(&m->lock);
    while (m->wants[tid] == FREE)
        pthread_cond_wait(&m->changed, &m->lock);
    pthread_mutex_unlock(&m->lock);
}

static int owner_of(struct manager *m, int res)
{
    pthread_mutex_lock(&m->lock);
    int o = m->owner[res];
    pthread_mutex_unlock(&m->lock);
    return o;
}

/* ---- 1. detect the cycle, release your own resource, retry ---- */

static struct manager mgr1;
static struct gate b_held;
static int t1_got_b, t2_deadlocks, t2_finished;

static void *cycle_t1(void *arg)
{
    (void)arg;
    must(acquire(&mgr1, 0, 0, -1), "T1 acquire A");
    gate_wait_for(&b_held, 1);                  /* T2 already holds B */
    t1_got_b = acquire(&mgr1, 0, 1, -1) == 0;   /* waits until T2 backs off */
    release(&mgr1, 0, 1);
    release(&mgr1, 0, 0);
    return NULL;
}

static void *cycle_t2(void *arg)
{
    (void)arg;
    must(acquire(&mgr1, 1, 1, -1), "T2 acquire B");
    gate_signal(&b_held);
    wait_until_waiting(&mgr1, 0);               /* T1 holds A and waits for B */

    if (acquire(&mgr1, 1, 0, -1) == EDEADLK) {  /* waiting would close the cycle */
        t2_deadlocks++;
        release(&mgr1, 1, 1);                   /* give up what this thread owns */
        must(acquire(&mgr1, 1, 0, -1), "T2 retry A");
        must(acquire(&mgr1, 1, 1, -1), "T2 retry B");
        t2_finished = 1;
        release(&mgr1, 1, 1);
        release(&mgr1, 1, 0);
    }
    return NULL;
}

static void experiment_cycle(void)
{
    pthread_t a, b;

    manager_init(&mgr1);
    gate_init(&b_held);
    spawn(&a, cycle_t1, NULL);
    spawn(&b, cycle_t2, NULL);
    pthread_join(a, NULL);
    pthread_join(b, NULL);

    printf("1. T1 holds A wants B, T2 holds B wants A: manager returned EDEADLK to T2 %d time(s); "
           "T2 released its own B and retried; T1 got B = %d, T2 finished = %d\n",
           t2_deadlocks, t1_got_b, t2_finished);
    check(t2_deadlocks == 1, "exactly one requester was refused");
    check(t1_got_b && t2_finished, "both threads finished after the refusal");
}

/* ---- 2. a timeout is not proof of deadlock and cannot take a lock away ---- */

static struct manager mgr2;
static struct gate slow_has_b, let_go;
static int to_rc, to_owner_after, to_cycle, to_release_rc, to_final_rc;

static void *slow_owner(void *arg)
{
    (void)arg;
    must(acquire(&mgr2, 1, 1, -1), "slow acquire B");
    gate_signal(&slow_has_b);
    gate_wait_for(&let_go, 1);          /* slow, not stuck: it will finish */
    release(&mgr2, 1, 1);
    return NULL;
}

static void *impatient(void *arg)
{
    (void)arg;
    gate_wait_for(&slow_has_b, 1);
    to_rc = acquire(&mgr2, 0, 1, TIMEOUT_MS);

    pthread_mutex_lock(&mgr2.lock);
    to_cycle = closes_cycle(&mgr2, 0, 1);
    pthread_mutex_unlock(&mgr2.lock);
    to_owner_after = owner_of(&mgr2, 1);
    to_release_rc = release(&mgr2, 0, 1);   /* not T1's lock to release */

    gate_signal(&let_go);
    to_final_rc = acquire(&mgr2, 0, 1, -1);
    release(&mgr2, 0, 1);
    return NULL;
}

static void experiment_timeout(void)
{
    pthread_t a, b;

    manager_init(&mgr2);
    gate_init(&slow_has_b);
    gate_init(&let_go);
    spawn(&a, slow_owner, NULL);
    spawn(&b, impatient, NULL);
    pthread_join(a, NULL);
    pthread_join(b, NULL);

    printf("2. %d ms timeout on B held by a slow owner: %s; cycle in the graph = %d; owner of B still T%d; "
           "releasing it from the waiter gives %s; after the owner finished, acquire gives %d\n",
           TIMEOUT_MS, to_rc == ETIMEDOUT ? "ETIMEDOUT" : "other", to_cycle, to_owner_after + 1,
           to_release_rc == EPERM ? "EPERM" : "other", to_final_rc);
    check(to_rc == ETIMEDOUT, "the timed request timed out");
    check(to_cycle == 0, "a slow owner is not a cycle");
    check(to_owner_after == 1, "the timeout did not move ownership");
    check(to_release_rc == EPERM, "a non-owner cannot release");
    check(to_final_rc == 0, "the request succeeds once the owner finishes");
}

/* ---- 3. lockstep retry with trylock makes no progress ---- */

static pthread_mutex_t lock_a = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t lock_b = PTHREAD_MUTEX_INITIALIZER;
static struct barrier2 step;

struct retrier {
    pthread_mutex_t *first;
    pthread_mutex_t *second;
    int failed_rounds;
    int completed;
};

static void *retry_worker(void *arg)
{
    struct retrier *r = arg;

    for (int round = 0; round < ROUNDS; round++) {
        must(pthread_mutex_lock(r->first), "lock first");
        barrier2_wait(&step);                       /* both now hold their first lock */
        int rc = pthread_mutex_trylock(r->second);
        barrier2_wait(&step);                       /* both have tried */
        if (rc == 0) {
            pthread_mutex_unlock(r->second);
            pthread_mutex_unlock(r->first);
            r->completed = 1;
            return NULL;
        }
        r->failed_rounds++;
        pthread_mutex_unlock(r->first);             /* back off: release our own lock */
        barrier2_wait(&step);                       /* and retry in lockstep */
    }
    return NULL;
}

static void experiment_lockstep(void)
{
    pthread_t a, b;
    struct retrier t1 = { &lock_a, &lock_b, 0, 0 };
    struct retrier t2 = { &lock_b, &lock_a, 0, 0 };

    barrier2_init(&step);
    spawn(&a, retry_worker, &t1);
    spawn(&b, retry_worker, &t2);
    pthread_join(a, NULL);
    pthread_join(b, NULL);

    printf("3. trylock, release, retry in lockstep: %d rounds, T1 failed %d, T2 failed %d, completed %d of 2 "
           "(backing off alone does not guarantee progress)\n",
           ROUNDS, t1.failed_rounds, t2.failed_rounds, t1.completed + t2.completed);
    check(t1.failed_rounds == ROUNDS && t2.failed_rounds == ROUNDS, "every lockstep round failed");
    check(t1.completed + t2.completed == 0, "no thread completed in lockstep");
}

/* ---- 4. one global lock order ---- */

static int ordered_done;

static void lock_pair_in_order(pthread_mutex_t *x, pthread_mutex_t *y)
{
    pthread_mutex_t *lo = (uintptr_t)x < (uintptr_t)y ? x : y;
    pthread_mutex_t *hi = lo == x ? y : x;

    must(pthread_mutex_lock(lo), "lock lower");
    must(pthread_mutex_lock(hi), "lock higher");
}

static pthread_mutex_t order_lock = PTHREAD_MUTEX_INITIALIZER;

static void *ordered_worker(void *arg)
{
    pthread_mutex_t **pair = arg;

    lock_pair_in_order(pair[0], pair[1]);
    pthread_mutex_lock(&order_lock);
    ordered_done++;
    pthread_mutex_unlock(&order_lock);
    pthread_mutex_unlock(pair[1]);
    pthread_mutex_unlock(pair[0]);
    return NULL;
}

static void experiment_order(void)
{
    pthread_t a, b;
    pthread_mutex_t *want1[2] = { &lock_a, &lock_b };   /* callers name them in opposite order */
    pthread_mutex_t *want2[2] = { &lock_b, &lock_a };

    spawn(&a, ordered_worker, want1);
    spawn(&b, ordered_worker, want2);
    pthread_join(a, NULL);
    pthread_join(b, NULL);

    printf("4. both threads lock the lower-addressed mutex first, although they name them in opposite order: "
           "completed %d of 2\n", ordered_done);
    check(ordered_done == 2, "ordered locking finished both threads");
}

int main(void)
{
    arm_deadline();
    experiment_cycle();
    experiment_timeout();
    experiment_lockstep();
    experiment_order();

    if (failures) {
        printf("%d check(s) failed\n", failures);
        return 1;
    }
    printf("OK\n");
    return 0;
}
