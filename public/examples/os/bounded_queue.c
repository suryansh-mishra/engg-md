/*
 * A bounded queue with a mutex and two condition variables.
 *
 * - Every wait sits in a while loop that re-checks its predicate with the
 *   mutex held, because a wakeup is only a hint.
 * - close() sets a flag and broadcasts, so consumers drain the queue and
 *   then stop instead of waiting forever. Contract: close() is called only
 *   AFTER every producer has been joined. This queue does not support close()
 *   racing with producers blocked in push(); that would need a closed-aware
 *   push and a broadcast on not_full.
 * - Every item carries a unique ID. Each consumer counts the IDs it received;
 *   after the joins the counts are merged and every ID must have been seen
 *   exactly once (count and sum alone cannot prove that). The program also
 *   checks that the queue never exceeded its capacity and that all threads
 *   were joined.
 */
#define _POSIX_C_SOURCE 200809L
#include <limits.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define CAPACITY 4
#define PRODUCERS 3
#define CONSUMERS 2
#define ITEMS_PER_PRODUCER 2000
#define TOTAL_ITEMS (PRODUCERS * ITEMS_PER_PRODUCER)
#define ID_STRIDE 100000

struct queue {
    pthread_mutex_t lock;
    pthread_cond_t not_full;
    pthread_cond_t not_empty;
    int items[CAPACITY];
    int head;
    int count;
    int max_count;
    bool closed;
};

static void check(int code, const char *what)
{
    if (code != 0) {
        fprintf(stderr, "%s: %s\n", what, strerror(code));
        exit(1);
    }
}

static void queue_init(struct queue *q)
{
    memset(q, 0, sizeof(*q));
    check(pthread_mutex_init(&q->lock, NULL), "mutex init");
    check(pthread_cond_init(&q->not_full, NULL), "cond init");
    check(pthread_cond_init(&q->not_empty, NULL), "cond init");
}

static void queue_destroy(struct queue *q)
{
    check(pthread_cond_destroy(&q->not_empty), "cond destroy");
    check(pthread_cond_destroy(&q->not_full), "cond destroy");
    check(pthread_mutex_destroy(&q->lock), "mutex destroy");
}

static void queue_push(struct queue *q, int value)
{
    check(pthread_mutex_lock(&q->lock), "lock");
    while (q->count == CAPACITY) {
        check(pthread_cond_wait(&q->not_full, &q->lock), "wait not_full");
    }
    q->items[(q->head + q->count) % CAPACITY] = value;
    q->count++;
    if (q->count > q->max_count)
        q->max_count = q->count;
    check(pthread_cond_signal(&q->not_empty), "signal not_empty");
    check(pthread_mutex_unlock(&q->lock), "unlock");
}

/* Returns false when the queue is closed and empty. */
static bool queue_pop(struct queue *q, int *value)
{
    check(pthread_mutex_lock(&q->lock), "lock");
    while (q->count == 0 && !q->closed) {
        check(pthread_cond_wait(&q->not_empty, &q->lock), "wait not_empty");
    }
    if (q->count == 0) {
        check(pthread_mutex_unlock(&q->lock), "unlock");
        return false;
    }
    *value = q->items[q->head];
    q->head = (q->head + 1) % CAPACITY;
    q->count--;
    check(pthread_cond_signal(&q->not_full), "signal not_full");
    check(pthread_mutex_unlock(&q->lock), "unlock");
    return true;
}

static void queue_close(struct queue *q)
{
    check(pthread_mutex_lock(&q->lock), "lock");
    q->closed = true;
    check(pthread_cond_broadcast(&q->not_empty), "broadcast");
    check(pthread_mutex_unlock(&q->lock), "unlock");
}

struct producer_arg {
    struct queue *q;
    int id;
};

struct consumer_result {
    struct queue *q;
    long count;
    long out_of_range;
    unsigned char seen[TOTAL_ITEMS]; /* per-ID occurrences, local to one consumer */
};

/* Map an item ID back to a dense index, or -1 if it is not one a producer could send. */
static int id_index(int id)
{
    int producer_id = id / ID_STRIDE;
    int n = id % ID_STRIDE;
    if (producer_id < 1 || producer_id > PRODUCERS || n < 1 || n > ITEMS_PER_PRODUCER)
        return -1;
    return (producer_id - 1) * ITEMS_PER_PRODUCER + (n - 1);
}

static void *producer(void *arg)
{
    struct producer_arg *p = arg;
    for (int i = 1; i <= ITEMS_PER_PRODUCER; i++)
        queue_push(p->q, p->id * ID_STRIDE + i);
    return NULL;
}

static void *consumer(void *arg)
{
    struct consumer_result *r = arg;
    int value;
    while (queue_pop(r->q, &value)) {
        int index = id_index(value);
        r->count++;
        if (index < 0)
            r->out_of_range++;
        else if (r->seen[index] < UCHAR_MAX)
            r->seen[index]++;
    }
    return NULL;
}

int main(void)
{
    struct queue q;
    queue_init(&q);

    pthread_t producers[PRODUCERS], consumers[CONSUMERS];
    struct producer_arg pargs[PRODUCERS];
    static struct consumer_result results[CONSUMERS];

    for (int i = 0; i < CONSUMERS; i++) {
        memset(&results[i], 0, sizeof results[i]);
        results[i].q = &q;
        check(pthread_create(&consumers[i], NULL, consumer, &results[i]), "create consumer");
    }
    for (int i = 0; i < PRODUCERS; i++) {
        pargs[i] = (struct producer_arg){&q, i + 1};
        check(pthread_create(&producers[i], NULL, producer, &pargs[i]), "create producer");
    }

    for (int i = 0; i < PRODUCERS; i++)
        check(pthread_join(producers[i], NULL), "join producer");
    queue_close(&q); /* safe: no producer can still be blocked in push() */
    for (int i = 0; i < CONSUMERS; i++)
        check(pthread_join(consumers[i], NULL), "join consumer");

    long total = 0, out_of_range = 0, missing = 0, duplicated = 0;
    for (int i = 0; i < CONSUMERS; i++) {
        total += results[i].count;
        out_of_range += results[i].out_of_range;
    }
    for (int index = 0; index < TOTAL_ITEMS; index++) {
        int occurrences = 0;
        for (int i = 0; i < CONSUMERS; i++)
            occurrences += results[i].seen[index];
        if (occurrences == 0)
            missing++;
        else if (occurrences > 1)
            duplicated++;
    }

    printf("delivered %ld of %d items; ids missing %ld, duplicated %ld, out of range %ld; "
           "max queue depth %d (capacity %d)\n",
           total, TOTAL_ITEMS, missing, duplicated, out_of_range, q.max_count, CAPACITY);
    int ok = total == TOTAL_ITEMS && missing == 0 && duplicated == 0 && out_of_range == 0 &&
             q.max_count <= CAPACITY && q.count == 0;
    queue_destroy(&q);
    return ok ? 0 : 1;
}
