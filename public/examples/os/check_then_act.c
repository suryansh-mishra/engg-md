/*
 * A race condition without a data race.
 *
 * Every access to `balance` happens while holding the mutex, so there is no
 * data race and the program is well defined. The logic is still wrong in
 * the first version: the check and the update are two separate critical
 * sections, and another thread can run between them.
 *
 * A rendezvous (mutex + condition variable) forces both threads to finish
 * their check before either updates, so the bad interleaving happens every
 * time and the output is deterministic. The second version performs the
 * check and the update in one critical section.
 */
#define _POSIX_C_SOURCE 200809L
#include <pthread.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define WITHDRAWALS 2
#define AMOUNT 80
#define INITIAL_BALANCE 100

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t checked_cv = PTHREAD_COND_INITIALIZER;
static int balance;
static int checked_count;
static int succeeded;
static bool use_rendezvous;

static void die(const char *what, int code)
{
    fprintf(stderr, "%s: %s\n", what, strerror(code));
    exit(1);
}

static void check(int code, const char *what)
{
    if (code != 0)
        die(what, code);
}

/* Wait until every thread has made its decision. */
static void rendezvous(void)
{
    check(pthread_mutex_lock(&lock), "lock");
    checked_count++;
    if (checked_count == WITHDRAWALS) {
        check(pthread_cond_broadcast(&checked_cv), "broadcast");
    }
    while (checked_count < WITHDRAWALS) {
        check(pthread_cond_wait(&checked_cv, &lock), "wait");
    }
    check(pthread_mutex_unlock(&lock), "unlock");
}

/* Check and update are separate critical sections: a race condition. */
static void *withdraw_check_then_act(void *arg)
{
    (void)arg;
    check(pthread_mutex_lock(&lock), "lock");
    bool allowed = balance >= AMOUNT;
    check(pthread_mutex_unlock(&lock), "unlock");

    if (use_rendezvous)
        rendezvous();

    if (allowed) {
        check(pthread_mutex_lock(&lock), "lock");
        balance -= AMOUNT;
        succeeded++;
        check(pthread_mutex_unlock(&lock), "unlock");
    }
    return NULL;
}

/* Check and update are one critical section: the invariant is preserved. */
static void *withdraw_atomic(void *arg)
{
    (void)arg;
    check(pthread_mutex_lock(&lock), "lock");
    if (balance >= AMOUNT) {
        balance -= AMOUNT;
        succeeded++;
    }
    check(pthread_mutex_unlock(&lock), "unlock");
    return NULL;
}

static void run(const char *label, void *(*fn)(void *))
{
    pthread_t threads[WITHDRAWALS];
    balance = INITIAL_BALANCE;
    checked_count = 0;
    succeeded = 0;

    for (int i = 0; i < WITHDRAWALS; i++)
        check(pthread_create(&threads[i], NULL, fn, NULL), "pthread_create");
    for (int i = 0; i < WITHDRAWALS; i++)
        check(pthread_join(threads[i], NULL), "pthread_join");

    printf("%-34s balance=%4d succeeded=%d %s\n", label, balance, succeeded,
           balance < 0 ? "<- invariant broken" : "ok");
}

int main(void)
{
    printf("start balance %d, %d threads each withdraw %d\n", INITIAL_BALANCE,
           WITHDRAWALS, AMOUNT);
    use_rendezvous = true;
    run("check then act (forced interleave)", withdraw_check_then_act);
    use_rendezvous = false;
    run("check and act in one section", withdraw_atomic);
    return 0;
}
