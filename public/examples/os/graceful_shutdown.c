/*
 * Graceful shutdown with a dedicated signal-waiting thread.
 *
 * Part 1 shows that standard signals coalesce while blocked.
 * Part 2 blocks SIGTERM in every thread, lets the main thread wait for it
 * synchronously with sigwait(), then stops and joins the workers. No work is
 * done inside an asynchronous signal handler.
 *
 * Build: cc -std=c11 -Wall -Wextra -pthread graceful_shutdown.c -o graceful_shutdown
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define WORKERS 3

static atomic_bool stop_requested;

struct worker {
    pthread_t thread;
    int id;
    long completed;
};

static void *worker_main(void *arg)
{
    struct worker *w = arg;
    struct timespec pause = { 0, 5 * 1000 * 1000 }; /* 5 ms per unit of work */
    while (!atomic_load_explicit(&stop_requested, memory_order_acquire)) {
        nanosleep(&pause, NULL);
        w->completed++; /* only this thread writes its own counter */
    }
    return NULL;
}

static int fail_code(const char *what, int code)
{
    fprintf(stderr, "%s: %s\n", what, strerror(code)); /* pthread calls return the code */
    return 1;
}

static int coalescing_demo(const sigset_t *set)
{
    for (int i = 0; i < 3; i++) {
        if (kill(getpid(), SIGUSR1) != 0) {
            perror("kill");
            return 1;
        }
    }
    int sig = 0;
    int rc = sigwait(set, &sig); /* returns an error number, not -1 */
    if (rc != 0) {
        return fail_code("sigwait", rc);
    }
    sigset_t pending;
    sigpending(&pending);
    printf("sent SIGUSR1 3 times while blocked; consumed 1; still pending: %s\n",
           sigismember(&pending, SIGUSR1) ? "yes" : "no");
    return 0;
}

int main(void)
{
    sigset_t usr1, term;
    sigemptyset(&usr1);
    sigaddset(&usr1, SIGUSR1);
    sigemptyset(&term);
    sigaddset(&term, SIGTERM);

    /* Block before creating threads: new threads inherit the mask. */
    sigset_t both = usr1;
    sigaddset(&both, SIGTERM);
    int rc = pthread_sigmask(SIG_BLOCK, &both, NULL);
    if (rc != 0) {
        return fail_code("pthread_sigmask", rc);
    }

    if (coalescing_demo(&usr1) != 0) {
        return 1;
    }

    struct worker workers[WORKERS];
    int started = 0;
    for (; started < WORKERS; started++) {
        workers[started].id = started;
        workers[started].completed = 0;
        rc = pthread_create(&workers[started].thread, NULL, worker_main, &workers[started]);
        if (rc != 0) {
            fail_code("pthread_create", rc);
            break;
        }
    }

    /* Stand-in for an operator or supervisor: terminate ourselves shortly. */
    struct timespec delay = { 0, 100 * 1000 * 1000 };
    nanosleep(&delay, NULL);
    if (kill(getpid(), SIGTERM) != 0) {
        perror("kill");
    }

    int sig = 0;
    rc = sigwait(&term, &sig);
    if (rc != 0) {
        fail_code("sigwait", rc);
    } else {
        printf("received signal %d: draining\n", sig);
    }

    atomic_store_explicit(&stop_requested, true, memory_order_release);
    long total = 0;
    for (int i = 0; i < started; i++) {
        rc = pthread_join(workers[i].thread, NULL);
        if (rc != 0) {
            return fail_code("pthread_join", rc);
        }
        total += workers[i].completed;
    }
    printf("all %d workers joined; completed work units: %s\n", started,
           total > 0 ? "> 0 (exact count varies by run)" : "0");
    return started == WORKERS ? 0 : 1;
}
