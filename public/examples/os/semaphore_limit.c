/*
 * Counting semaphores: limiting concurrency and remembering posts.
 *
 * Uses a named POSIX semaphore (sem_open + sem_unlink) because unnamed
 * sem_init is not supported on macOS. The same code runs on Linux.
 * Unlike pthread_* functions, sem_* functions return -1 and set errno.
 *
 * Demo 1: WORKERS threads compete for LIMIT permits. The program records
 * the highest number of threads inside the limited section at once and
 * checks that it never exceeds LIMIT.
 *
 * Demo 2: a post made before anyone waits is remembered as a permit. That
 * is the difference from a condition variable signal, which is lost if no
 * thread is waiting.
 *
 * A semaphore has no owner: any thread may post, not only a thread that
 * previously waited.
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <semaphore.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define WORKERS 8
#define LIMIT 3
#define ROUNDS 5

static sem_t *permits;
static pthread_mutex_t stats_lock = PTHREAD_MUTEX_INITIALIZER;
static int active;
static int max_active;
static long entries;

static void check_pthread(int code, const char *what)
{
    if (code != 0) {
        fprintf(stderr, "%s: %s\n", what, strerror(code));
        exit(1);
    }
}

static void sem_wait_retry(sem_t *s)
{
    while (sem_wait(s) == -1) {
        if (errno != EINTR) {
            perror("sem_wait");
            exit(1);
        }
    }
}

static void sem_post_checked(sem_t *s)
{
    if (sem_post(s) == -1) {
        perror("sem_post");
        exit(1);
    }
}

static void *worker(void *arg)
{
    (void)arg;
    const struct timespec pause = {0, 2 * 1000 * 1000};
    for (int i = 0; i < ROUNDS; i++) {
        sem_wait_retry(permits);

        check_pthread(pthread_mutex_lock(&stats_lock), "lock");
        active++;
        entries++;
        if (active > max_active)
            max_active = active;
        check_pthread(pthread_mutex_unlock(&stats_lock), "unlock");

        nanosleep(&pause, NULL); /* hold the permit for a moment */

        check_pthread(pthread_mutex_lock(&stats_lock), "lock");
        active--;
        check_pthread(pthread_mutex_unlock(&stats_lock), "unlock");

        sem_post_checked(permits);
    }
    return NULL;
}

static sem_t *open_private_semaphore(unsigned initial)
{
    char name[32];
    snprintf(name, sizeof(name), "/os_sem_%ld", (long)getpid());
    sem_t *s = sem_open(name, O_CREAT | O_EXCL, 0600, initial);
    if (s == SEM_FAILED) {
        perror("sem_open");
        exit(1);
    }
    if (sem_unlink(name) == -1) { /* removes the name; the open handle stays valid */
        perror("sem_unlink");
        exit(1);
    }
    return s;
}

int main(void)
{
    permits = open_private_semaphore(LIMIT);

    pthread_t threads[WORKERS];
    for (int i = 0; i < WORKERS; i++)
        check_pthread(pthread_create(&threads[i], NULL, worker, NULL), "pthread_create");
    for (int i = 0; i < WORKERS; i++)
        check_pthread(pthread_join(threads[i], NULL), "pthread_join");

    printf("demo 1: %d workers, %d permits: %ld entries, max inside at once = %d (%s)\n", WORKERS,
           LIMIT, entries, max_active, max_active <= LIMIT ? "within limit" : "LIMIT EXCEEDED");
    int ok = max_active <= LIMIT && entries == (long)WORKERS * ROUNDS;

    if (sem_close(permits) == -1) {
        perror("sem_close");
        return 1;
    }

    sem_t *gate = open_private_semaphore(0);
    sem_post_checked(gate);
    sem_post_checked(gate); /* two posts, nobody waiting yet */
    int got = 0;
    for (int i = 0; i < 3; i++) {
        if (sem_trywait(gate) == 0) {
            got++;
        } else if (errno != EAGAIN) {
            perror("sem_trywait");
            return 1;
        }
    }
    printf("demo 2: 2 posts before any wait, then 3 trywait calls: %d succeeded, %d got EAGAIN\n", got,
           3 - got);
    ok = ok && got == 2;

    if (sem_close(gate) == -1) {
        perror("sem_close");
        return 1;
    }
    return ok ? 0 : 1;
}
