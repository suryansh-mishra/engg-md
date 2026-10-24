/*
 * Semaphore deep dive: a counter of permits with no owner.
 *
 * A. A semaphore that starts at 1 can behave like a lock, but nothing ties a
 *    post to the thread that waited. After T1 waits (count 0), a post from a
 *    different thread makes one permit available, T2 gets in, and two threads
 *    are inside at once. When both are done the count has grown to 2.
 * B. A post made before any wait is remembered. (A condition variable signal
 *    with no waiter is not; see condition-variable.c.)
 * C. With N permits, at most N workers are inside at once. That is a cap on
 *    concurrency, not a limit on how fast workers may start.
 *
 * Named semaphores are used because macOS does not implement sem_init. Each
 * is unlinked as soon as it is open, so nothing is left behind.
 * Gates (mutex plus condition variable) force every schedule, so the output
 * is the same on every run and no sleep is used.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror -pthread semaphore.c -o semaphore
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <semaphore.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdbool.h>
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

static sem_t *open_sem(unsigned initial)
{
    static int serial;
    char name[32];
    snprintf(name, sizeof name, "/tsem_%ld_%d", (long)getpid(), serial++);
    sem_t *s = sem_open(name, O_CREAT | O_EXCL, 0600, initial);
    if (s == SEM_FAILED) {
        perror("sem_open");
        exit(2);
    }
    sem_unlink(name);
    return s;
}

static int drain(sem_t *s)
{
    int n = 0;
    while (sem_trywait(s) == 0)
        n++;
    return n;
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

/* ---- A: binary semaphore, post from a thread that never waited ---- */

static sem_t *bin;
static struct gate t1_inside, stray_posted, t2_decided;
static atomic_int occupancy, max_occupancy;
static int t2_trywait_result = -1;

static void enter(void)
{
    int now = atomic_fetch_add(&occupancy, 1) + 1;
    int seen = atomic_load(&max_occupancy);
    while (now > seen && !atomic_compare_exchange_weak(&max_occupancy, &seen, now))
        ;
}

static void *thread_one(void *arg)
{
    (void)arg;
    sem_wait(bin);                      /* count 1 -> 0: T1 is "inside" */
    enter();
    gate_signal(&t1_inside);
    gate_wait_for(&t2_decided, 1);      /* leave only after T2 has tried to enter */
    atomic_fetch_sub(&occupancy, 1);
    sem_post(bin);
    return NULL;
}

static void *stray_poster(void *arg)
{
    (void)arg;
    gate_wait_for(&t1_inside, 1);
    sem_post(bin);                      /* this thread never waited, and nothing objects */
    gate_signal(&stray_posted);
    return NULL;
}

static void *thread_two(void *arg)
{
    (void)arg;
    gate_wait_for(&stray_posted, 1);
    t2_trywait_result = sem_trywait(bin);
    if (t2_trywait_result == 0)
        enter();
    gate_signal(&t2_decided);
    if (t2_trywait_result == 0) {
        atomic_fetch_sub(&occupancy, 1);
        sem_post(bin);
    }
    return NULL;
}

/* ---- C: N permits cap concurrency ---- */

#define WORKERS 5
#define PERMITS 2

static sem_t *cap;
static struct gate entered, go[WORKERS];
static atomic_int inside, max_inside, finished;

static void *capped_worker(void *arg)
{
    int id = (int)(long)arg;
    sem_wait(cap);
    int now = atomic_fetch_add(&inside, 1) + 1;
    int seen = atomic_load(&max_inside);
    while (now > seen && !atomic_compare_exchange_weak(&max_inside, &seen, now))
        ;
    gate_signal(&entered);
    gate_wait_for(&go[id], 1);          /* hold the permit until main says so */
    atomic_fetch_sub(&inside, 1);
    atomic_fetch_add(&finished, 1);
    sem_post(cap);
    return NULL;
}

int main(void)
{
    arm_deadline();
    gate_init(&t1_inside);
    gate_init(&stray_posted);
    gate_init(&t2_decided);
    bin = open_sem(1);
    pthread_t a, b, c;
    if (pthread_create(&a, NULL, thread_one, NULL) != 0)
        exit(2);
    if (pthread_create(&b, NULL, stray_poster, NULL) != 0)
        exit(2);
    if (pthread_create(&c, NULL, thread_two, NULL) != 0)
        exit(2);
    pthread_join(a, NULL);
    pthread_join(b, NULL);
    pthread_join(c, NULL);
    int permits_now = drain(bin);
    printf("A. semaphore started at 1: stray post let T2 in (trywait %s); peak threads inside = %d; permits left after both finished = %d\n",
           t2_trywait_result == 0 ? "succeeded" : "failed", atomic_load(&max_occupancy), permits_now);
    check(t2_trywait_result == 0, "a post from a non-waiter admits another thread");
    check(atomic_load(&max_occupancy) == 2, "two threads were inside a count-1 semaphore");
    check(permits_now == 2, "the count grew from 1 to 2");
    sem_close(bin);

    sem_t *early = open_sem(0);
    sem_post(early);
    int remembered = sem_trywait(early);
    int again = sem_trywait(early);
    printf("B. post with nobody waiting: later wait %s; second wait %s\n",
           remembered == 0 ? "returned at once" : "would block", again == -1 && errno == EAGAIN ? "would block" : "returned");
    check(remembered == 0, "post before wait is remembered");
    check(again == -1 && errno == EAGAIN, "one post is one permit");
    sem_close(early);

    gate_init(&entered);
    for (int i = 0; i < WORKERS; i++)
        gate_init(&go[i]);
    cap = open_sem(PERMITS);
    pthread_t w[WORKERS];
    for (long i = 0; i < WORKERS; i++)
        if (pthread_create(&w[i], NULL, capped_worker, (void *)i) != 0)
            exit(2);
    gate_wait_for(&entered, PERMITS);
    int spare = sem_trywait(cap);
    int inside_now = atomic_load(&inside);
    printf("C. %d workers, %d permits: while all permits are held, inside = %d and a further try-wait %s\n",
           WORKERS, PERMITS, inside_now, spare == -1 && errno == EAGAIN ? "fails with EAGAIN" : "succeeded");
    check(inside_now == PERMITS, "exactly PERMITS workers are inside");
    check(spare == -1 && errno == EAGAIN, "no permit is left");
    for (int i = 0; i < WORKERS; i++)
        gate_signal(&go[i]);
    for (int i = 0; i < WORKERS; i++)
        pthread_join(w[i], NULL);
    printf("   all %d workers finished; peak inside = %d\n", atomic_load(&finished), atomic_load(&max_inside));
    check(atomic_load(&finished) == WORKERS, "every worker finished");
    check(atomic_load(&max_inside) == PERMITS, "the cap was never exceeded");
    check(drain(cap) == PERMITS, "all permits came back");
    sem_close(cap);

    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}
