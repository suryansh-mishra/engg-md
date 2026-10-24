/*
 * A minimal futex-based mutex (Linux only).
 *
 * Status: written to follow futex(2) and the three-state design in Ulrich
 * Drepper's "Futexes Are Tricky". It was NOT compiled or executed on the
 * author's macOS host. Treat it as an illustration of how a user-space lock
 * can use the kernel only when it must block, not as a replacement for
 * pthread_mutex_t. On other systems this file prints a notice and exits.
 *
 * State word:
 *   0 = unlocked
 *   1 = locked, no waiters known
 *   2 = locked, there may be waiters
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>

#ifndef __linux__

int main(void)
{
    puts("futex_mutex.c uses the Linux futex(2) system call; nothing to run on this system.");
    return 0;
}

#else

#include <errno.h>
#include <linux/futex.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#define THREADS 4
#define ITERATIONS 100000

_Static_assert(sizeof(atomic_uint) == 4, "futex word must be 32 bits");

struct futex_mutex {
    atomic_uint state;
};

static long futex(atomic_uint *word, int op, unsigned val)
{
    return syscall(SYS_futex, (uint32_t *)word, op | FUTEX_PRIVATE_FLAG, val, NULL, NULL, 0);
}

static void futex_wait_if_equal(atomic_uint *word, unsigned expected)
{
    if (futex(word, FUTEX_WAIT, expected) == -1 && errno != EAGAIN && errno != EINTR) {
        perror("futex wait");
        exit(1);
    }
}

static void futex_wake_one(atomic_uint *word)
{
    if (futex(word, FUTEX_WAKE, 1) == -1) {
        perror("futex wake");
        exit(1);
    }
}

static void fm_lock(struct futex_mutex *m)
{
    unsigned c = 0;
    if (atomic_compare_exchange_strong_explicit(&m->state, &c, 1, memory_order_acquire,
                                                memory_order_relaxed)) {
        return; /* uncontended: no system call */
    }
    if (c != 2)
        c = atomic_exchange_explicit(&m->state, 2, memory_order_acquire);
    while (c != 0) {
        futex_wait_if_equal(&m->state, 2); /* sleeps only if the word is still 2 */
        c = atomic_exchange_explicit(&m->state, 2, memory_order_acquire);
    }
}

static void fm_unlock(struct futex_mutex *m)
{
    if (atomic_fetch_sub_explicit(&m->state, 1, memory_order_release) != 1) {
        atomic_store_explicit(&m->state, 0, memory_order_release);
        futex_wake_one(&m->state);
    }
}

static struct futex_mutex mutex;
static long counter; /* ordinary variable protected by the mutex */

static void *worker(void *arg)
{
    (void)arg;
    for (int i = 0; i < ITERATIONS; i++) {
        fm_lock(&mutex);
        counter++;
        fm_unlock(&mutex);
    }
    return NULL;
}

int main(void)
{
    pthread_t threads[THREADS];
    for (int i = 0; i < THREADS; i++) {
        int rc = pthread_create(&threads[i], NULL, worker, NULL);
        if (rc != 0) {
            fprintf(stderr, "pthread_create: %s\n", strerror(rc));
            return 1;
        }
    }
    for (int i = 0; i < THREADS; i++) {
        int rc = pthread_join(threads[i], NULL);
        if (rc != 0) {
            fprintf(stderr, "pthread_join: %s\n", strerror(rc));
            return 1;
        }
    }
    long expected = (long)THREADS * ITERATIONS;
    printf("count=%ld expected=%ld %s\n", counter, expected, counter == expected ? "ok" : "WRONG");
    return counter == expected ? 0 : 1;
}

#endif
