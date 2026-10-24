/*
 * Condition variable deep dive: wait on a predicate, not on a signal.
 *
 * A. Lost notification. The waiter looks at the flag outside the mutex, then
 *    the notifier sets it and signals before the waiter has begun to wait.
 *    The signal had no waiter and is gone. A bounded timed wait then times out
 *    while the flag is true. (The flag is atomic so the program has no data
 *    race; the bug here is the lost signal, not a torn read.)
 * B. The correct pattern, while (!ready) wait, handles both orders. The
 *    "waiter first" order is forced by signalling an event while the waiter
 *    holds the mutex: the notifier can only take the mutex after the waiter
 *    has released it inside pthread_cond_wait, so the unlock and the sleep
 *    cannot have a gap between them.
 * C. A wakeup with the predicate still false. A real spurious wakeup cannot be
 *    ordered on demand, so a broadcast made before the state changes stands in
 *    for it. A while loop waits again; an if statement walks through.
 *
 * Gates (mutex plus condition variable) fix each schedule; no sleeps are used.
 * The only timed wait is the bounded one in A.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror -pthread condition-variable.c -o condition-variable
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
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

static pthread_mutex_t m = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t c = PTHREAD_COND_INITIALIZER;

static void spawn(pthread_t *t, void *(*fn)(void *), void *arg)
{
    if (pthread_create(t, NULL, fn, arg) != 0)
        exit(2);
}

/* ---- A: the flag is checked outside the guard ---- */

static atomic_bool a_ready;
static struct gate a_checked, a_notified;
static int a_result = -1;
static bool a_ready_after;

static void *a_waiter(void *arg)
{
    (void)arg;
    if (!atomic_load(&a_ready)) {          /* the check is not under the mutex */
        gate_signal(&a_checked);
        gate_wait_for(&a_notified, 1);     /* the notifier now runs to completion */
        struct timespec until;
        clock_gettime(CLOCK_REALTIME, &until);
        until.tv_nsec += 100 * 1000000L;
        if (until.tv_nsec >= 1000000000L) {
            until.tv_sec++;
            until.tv_nsec -= 1000000000L;
        }
        pthread_mutex_lock(&m);
        do {
            a_result = pthread_cond_timedwait(&c, &m, &until);
        } while (a_result == 0);           /* ignore stray wakeups; wait out the 100 ms */
        a_ready_after = atomic_load(&a_ready);
        pthread_mutex_unlock(&m);
    }
    return NULL;
}

static void *a_notifier(void *arg)
{
    (void)arg;
    gate_wait_for(&a_checked, 1);
    pthread_mutex_lock(&m);
    atomic_store(&a_ready, true);
    pthread_cond_signal(&c);               /* nobody is waiting: this signal is lost */
    pthread_mutex_unlock(&m);
    gate_signal(&a_notified);
    return NULL;
}

/* ---- B and C: wait on the predicate under the mutex ---- */

struct run {
    bool use_while;
    bool wait_first;
    bool ready;                            /* protected by m */
    int waits;                             /* how many times the waiter called pthread_cond_wait */
    bool proceeded_ready;                  /* the predicate when the waiter went on */
    struct gate entered, woke, notified;
};

static void run_init(struct run *r, bool use_while, bool wait_first)
{
    memset(r, 0, sizeof *r);
    r->use_while = use_while;
    r->wait_first = wait_first;
    gate_init(&r->entered);
    gate_init(&r->woke);
    gate_init(&r->notified);
}

static void *waiter(void *arg)
{
    struct run *r = arg;
    pthread_mutex_lock(&m);
    if (r->wait_first) {
        gate_signal(&r->entered);          /* signalled while holding m: see header */
    } else {
        pthread_mutex_unlock(&m);
        gate_wait_for(&r->notified, 1);
        pthread_mutex_lock(&m);
    }
    if (r->use_while) {
        while (!r->ready) {
            r->waits++;
            pthread_cond_wait(&c, &m);
            gate_signal(&r->woke);
        }
    } else if (!r->ready) {
        r->waits++;
        pthread_cond_wait(&c, &m);
        gate_signal(&r->woke);
    }
    r->proceeded_ready = r->ready;
    pthread_mutex_unlock(&m);
    return NULL;
}

static void make_ready(struct run *r)
{
    pthread_mutex_lock(&m);
    r->ready = true;
    pthread_cond_signal(&c);
    pthread_mutex_unlock(&m);
}

int main(void)
{
    arm_deadline();
    pthread_t t1, t2;

    gate_init(&a_checked);
    gate_init(&a_notified);
    spawn(&t1, a_waiter, NULL);
    spawn(&t2, a_notifier, NULL);
    pthread_join(t1, NULL);
    pthread_join(t2, NULL);
    printf("A. flag checked outside the mutex: the signal was lost, and a 100 ms timed wait %s while the flag was %s\n",
           a_result == ETIMEDOUT ? "timed out" : "returned early", a_ready_after ? "true" : "false");
    check(a_result == ETIMEDOUT && a_ready_after, "a signal sent before the wait is not remembered");

    struct run r;
    run_init(&r, true, false);
    spawn(&t1, waiter, &r);
    make_ready(&r);
    gate_signal(&r.notified);
    pthread_join(t1, NULL);
    printf("B. notify first: the waiter %s and went on with ready=%s\n", r.waits == 0 ? "never had to wait" : "waited",
           r.proceeded_ready ? "true" : "false");
    check(r.waits == 0 && r.proceeded_ready, "a predicate that is already true needs no wait");

    run_init(&r, true, true);
    spawn(&t1, waiter, &r);
    gate_wait_for(&r.entered, 1);
    make_ready(&r);                        /* succeeds only after the waiter is asleep */
    pthread_join(t1, NULL);
    printf("   wait first: the waiter %s, was woken, and went on with ready=%s\n", r.waits >= 1 ? "slept" : "did not sleep",
           r.proceeded_ready ? "true" : "false");
    check(r.waits >= 1 && r.proceeded_ready, "a sleeping waiter is woken once the predicate is true");

    for (int use_while = 1; use_while >= 0; use_while--) {
        run_init(&r, use_while, true);
        spawn(&t1, waiter, &r);
        gate_wait_for(&r.entered, 1);
        pthread_mutex_lock(&m);
        pthread_cond_broadcast(&c);        /* a wakeup while the predicate is still false */
        pthread_mutex_unlock(&m);
        gate_wait_for(&r.woke, 1);
        make_ready(&r);
        pthread_join(t1, NULL);
        printf("C. wakeup with predicate false, %s version: waiter went on with ready=%s%s\n", use_while ? "while" : "if",
               r.proceeded_ready ? "true" : "false", use_while ? " after waiting again" : " (wrong)");
        if (use_while)
            check(r.waits >= 2 && r.proceeded_ready, "the while loop waits again and goes on only when ready");
        else
            check(!r.proceeded_ready, "the if version goes on with the predicate false");
    }

    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}
