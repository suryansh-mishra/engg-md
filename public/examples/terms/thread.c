/*
 * Thread deep dive: what is private to a thread and what is not.
 *
 * Experiment 1: stack variable, thread-local variable and errno are private; a
 *               global is shared. A barrier forces both threads to write
 *               before either reads, so an overlap would be visible.
 * Experiment 2: one thread can use a pointer to another thread's stack
 *               variable. "Own stack" means separately allocated, not protected.
 * Experiment 3: the classic loop-variable bug, replayed with an explicit
 *               schedule. The shared variable is atomic so the program has no
 *               data race; the real bug usually uses a plain int, which does.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror -pthread thread.c -o thread
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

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

static void die(const char *what, int err)
{
    fprintf(stderr, "%s: error %d\n", what, err);
    exit(2);
}

/* A one-shot event and a reusable two-party barrier, built from a mutex and a condition variable. */
struct gate {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    bool open;
};

#define GATE_INIT { PTHREAD_MUTEX_INITIALIZER, PTHREAD_COND_INITIALIZER, false }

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

struct barrier2 {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    int arrived;
};

static void barrier2_wait(struct barrier2 *b)
{
    pthread_mutex_lock(&b->lock);
    b->arrived++;
    if (b->arrived == 2) {
        pthread_cond_broadcast(&b->cond);
    } else {
        while (b->arrived < 2)
            pthread_cond_wait(&b->cond, &b->lock);
    }
    pthread_mutex_unlock(&b->lock);
}

/* ---- Experiment 1: private versus shared ---- */

static _Thread_local int tls_value;
static atomic_int shared_message;
static struct barrier2 both_wrote = { PTHREAD_MUTEX_INITIALIZER, PTHREAD_COND_INITIALIZER, 0 };
static struct gate message_ready = GATE_INIT;

struct private_result {
    int id;
    uintptr_t stack_addr;              /* integer snapshot taken while the local is alive */
    int tls_after;
    int errno_after;
    int message_seen;
};

static void *private_worker(void *arg)
{
    struct private_result *r = arg;
    int local = r->id;                 /* lives on this thread's own stack */
    r->stack_addr = (uintptr_t)&local; /* compare this number later, never the dead pointer */
    tls_value = 10 + r->id;
    errno = 100 + r->id;               /* errno is per-thread, so this cannot clash */
    if (r->id == 0) {
        atomic_store(&shared_message, 42);
        gate_open(&message_ready);
    } else {
        gate_wait(&message_ready);
        r->message_seen = atomic_load(&shared_message);
    }
    barrier2_wait(&both_wrote);        /* both threads have written; now read back */
    r->tls_after = tls_value;
    r->errno_after = errno;
    return NULL;
}

static void experiment_private(void)
{
    pthread_t t[2];
    struct private_result r[2] = { { .id = 0 }, { .id = 1 } };
    for (int i = 0; i < 2; i++)
        if (pthread_create(&t[i], NULL, private_worker, &r[i]) != 0)
            die("pthread_create", 1);
    for (int i = 0; i < 2; i++)
        pthread_join(t[i], NULL);
    printf("1. stack addresses differ: %s; TLS values %d and %d; errno values %d and %d\n",
           r[0].stack_addr != r[1].stack_addr ? "yes" : "no",
           r[0].tls_after, r[1].tls_after, r[0].errno_after, r[1].errno_after);
    printf("   thread 1 read the shared global written by thread 0: %d\n", r[1].message_seen);
    check(r[0].stack_addr != r[1].stack_addr, "stacks are distinct");
    check(r[0].tls_after == 10 && r[1].tls_after == 11, "thread-local values stay private");
    check(r[0].errno_after == 100 && r[1].errno_after == 101, "errno is per-thread");
    check(r[1].message_seen == 42, "globals are shared");
}

/* ---- Experiment 2: another thread's stack is reachable ---- */

static _Atomic(int *) exported;
static struct gate exported_ready = GATE_INIT, edited = GATE_INIT;
static int stack_before, stack_after;

static void *stack_owner(void *arg)
{
    (void)arg;
    int mine = 7;
    stack_before = mine;
    atomic_store(&exported, &mine);
    gate_open(&exported_ready);
    gate_wait(&edited);                /* keep this frame alive until the other thread is done */
    stack_after = mine;
    return NULL;
}

static void *stack_editor(void *arg)
{
    (void)arg;
    gate_wait(&exported_ready);
    int *p = atomic_load(&exported);
    *p += 1;
    gate_open(&edited);
    return NULL;
}

static void experiment_stack_pointer(void)
{
    pthread_t a, b;
    if (pthread_create(&a, NULL, stack_owner, NULL) != 0)
        die("pthread_create", 1);
    if (pthread_create(&b, NULL, stack_editor, NULL) != 0)
        die("pthread_create", 1);
    pthread_join(a, NULL);
    pthread_join(b, NULL);
    printf("2. a variable on thread A's stack went from %d to %d, edited by thread B\n", stack_before, stack_after);
    check(stack_before == 7 && stack_after == 8, "another thread can write a live stack variable");
}

/* ---- Experiment 3: the loop-variable address bug ---- */

#define WORKERS 3
static struct gate loop_finished = GATE_INIT;

struct arg_slot {
    int value;
};

static void *read_shared_slot(void *arg)
{
    gate_wait(&loop_finished);
    return (void *)(long)atomic_load((atomic_int *)arg);
}

static void *read_own_slot(void *arg)
{
    gate_wait(&loop_finished);
    return (void *)(long)((struct arg_slot *)arg)->value;
}

static void experiment_loop_variable(void)
{
    pthread_t t[WORKERS];
    atomic_int shared_i;
    struct arg_slot own[WORKERS];
    long seen_shared[WORKERS], seen_own[WORKERS];
    void *ret;

    for (int mode = 0; mode < 2; mode++) {
        loop_finished.open = false;
        atomic_init(&shared_i, 0);
        for (int i = 0; i < WORKERS; i++) {
            own[i].value = i;
            atomic_store(&shared_i, i);
            void *(*fn)(void *) = mode == 0 ? read_shared_slot : read_own_slot;
            void *arg = mode == 0 ? (void *)&shared_i : (void *)&own[i];
            if (pthread_create(&t[i], NULL, fn, arg) != 0)
                die("pthread_create", 1);
        }
        atomic_store(&shared_i, WORKERS);   /* the loop ended; the variable moved on */
        gate_open(&loop_finished);
        for (int i = 0; i < WORKERS; i++) {
            pthread_join(t[i], &ret);
            (mode == 0 ? seen_shared : seen_own)[i] = (long)ret;
        }
    }
    printf("3. threads that kept the address of the loop variable saw: %ld %ld %ld\n",
           seen_shared[0], seen_shared[1], seen_shared[2]);
    printf("   threads that got their own argument saw: %ld %ld %ld\n", seen_own[0], seen_own[1], seen_own[2]);
    for (int i = 0; i < WORKERS; i++) {
        check(seen_shared[i] == WORKERS, "shared slot shows the final value");
        check(seen_own[i] == i, "own slot keeps its value");
    }
}

int main(void)
{
    arm_deadline();
    experiment_private();
    experiment_stack_pointer();
    experiment_loop_variable();
    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}
