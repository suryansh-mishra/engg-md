/*
 * False sharing and locality, measured.
 *
 * Part 1: two threads each update their own counter. In the "adjacent"
 * layout both counters sit in the same cache line. In the "padded" layout
 * they are far apart. Each counter has a single writer and uses relaxed
 * atomic increments, so there is no data race in either layout. Only the
 * layout differs. (Replacing the increment with a separate relaxed load
 * and store changed the result on the author's host, so the instruction
 * sequence matters as well as the layout.)
 *
 * Part 2: sum a matrix in row order and in column order.
 *
 * It prints measured times only. Results depend on the CPU, the compiler
 * flags, and what else is running, so run it several times.
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define ITERATIONS 20000000UL
#define REPEATS 5
#define PAD_BYTES 256 /* larger than the common 64- and 128-byte lines */
#define MATRIX_N 2048

struct layout {
    const char *name;
    size_t stride_bytes;
};

struct worker {
    atomic_ulong *counter;
    unsigned long iterations;
};

static double now_seconds(void)
{
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        perror("clock_gettime");
        exit(1);
    }
    return (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
}

static void *increment(void *arg)
{
    struct worker *w = arg;
    for (unsigned long i = 0; i < w->iterations; i++) {
        atomic_fetch_add_explicit(w->counter, 1, memory_order_relaxed);
    }
    return NULL;
}

static int run_once(size_t stride_bytes, double *seconds)
{
    unsigned char *block = NULL;
    int rc = posix_memalign((void **)&block, PAD_BYTES, 2 * PAD_BYTES);
    if (rc != 0) {
        fprintf(stderr, "posix_memalign: %s\n", strerror(rc));
        return -1;
    }
    memset(block, 0, 2 * PAD_BYTES);

    atomic_ulong *a = (atomic_ulong *)block;
    atomic_ulong *b = (atomic_ulong *)(block + stride_bytes);
    atomic_init(a, 0);
    atomic_init(b, 0);

    struct worker w[2] = {
        {a, ITERATIONS},
        {b, ITERATIONS},
    };
    pthread_t threads[2];
    int started = 0;
    double start = now_seconds();
    for (; started < 2; started++) {
        rc = pthread_create(&threads[started], NULL, increment, &w[started]);
        if (rc != 0) {
            fprintf(stderr, "pthread_create: %s\n", strerror(rc));
            break;
        }
    }
    for (int i = 0; i < started; i++) {
        rc = pthread_join(threads[i], NULL);
        if (rc != 0) {
            fprintf(stderr, "pthread_join: %s\n", strerror(rc));
        }
    }
    *seconds = now_seconds() - start;

    int ok = started == 2 && atomic_load(a) == ITERATIONS && atomic_load(b) == ITERATIONS;
    free(block);
    return ok ? 0 : -1;
}

static long long sum_matrix(const int *m, int by_rows)
{
    long long total = 0;
    if (by_rows) {
        for (int i = 0; i < MATRIX_N; i++)
            for (int j = 0; j < MATRIX_N; j++)
                total += m[(size_t)i * MATRIX_N + j];
    } else {
        for (int j = 0; j < MATRIX_N; j++)
            for (int i = 0; i < MATRIX_N; i++)
                total += m[(size_t)i * MATRIX_N + j];
    }
    return total;
}

int main(void)
{
    const struct layout layouts[] = {
        {"adjacent (8 bytes apart)", sizeof(atomic_ulong)},
        {"padded (256 bytes apart)", PAD_BYTES},
    };

    printf("two writers, %lu increments each, best of %d runs\n", ITERATIONS, REPEATS);
    for (size_t l = 0; l < 2; l++) {
        double best = 1e9;
        for (int r = 0; r < REPEATS; r++) {
            double t;
            if (run_once(layouts[l].stride_bytes, &t) != 0) {
                fprintf(stderr, "run failed or counters wrong\n");
                return 1;
            }
            if (t < best)
                best = t;
        }
        printf("%-26s %.3f s\n", layouts[l].name, best);
    }

    int *m = malloc(sizeof(int) * (size_t)MATRIX_N * MATRIX_N);
    if (m == NULL) {
        fprintf(stderr, "malloc failed\n");
        return 1;
    }
    for (size_t i = 0; i < (size_t)MATRIX_N * MATRIX_N; i++)
        m[i] = (int)(i & 7);

    for (int by_rows = 1; by_rows >= 0; by_rows--) {
        double best = 1e9;
        long long total = 0;
        for (int r = 0; r < REPEATS; r++) {
            double start = now_seconds();
            total = sum_matrix(m, by_rows);
            double t = now_seconds() - start;
            if (t < best)
                best = t;
        }
        printf("matrix %dx%d, %-12s %.4f s (sum %lld)\n", MATRIX_N, MATRIX_N,
               by_rows ? "row order" : "column order", best, total);
    }
    free(m);
    return 0;
}
