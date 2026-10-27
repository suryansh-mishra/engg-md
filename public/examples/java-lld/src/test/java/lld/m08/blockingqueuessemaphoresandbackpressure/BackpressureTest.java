package lld.m08.blockingqueuessemaphoresandbackpressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BackpressureTest {

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void shutdown(ExecutorService pool) throws InterruptedException {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    @Timeout(30)
    void everyOfferedItemIsHandledExactlyOnce() throws Exception {
        Map<Integer, Integer> handled = new ConcurrentHashMap<>();
        BoundedPipeline<Integer> pipeline = new BoundedPipeline<>(8, 2, i -> handled.merge(i, 1, Integer::sum));
        int producers = 3;
        int perProducer = 500;
        ExecutorService pool = Executors.newFixedThreadPool(producers);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int p = 0; p < producers; p++) {
                int base = p * perProducer;
                work.add(pool.submit(() -> {
                    for (int i = 0; i < perProducer; i++) {
                        assertTrue(pipeline.offer(base + i, 10, TimeUnit.SECONDS));
                    }
                    return null;
                }));
            }
            for (Future<?> future : work) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            shutdown(pool);
        }
        assertEquals(List.of(), pipeline.close(10, TimeUnit.SECONDS));
        assertEquals(producers * perProducer, handled.size());
        assertTrue(handled.values().stream().allMatch(n -> n == 1));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void fullQueueTurnsIntoAFalseOfferInsteadOfUnboundedGrowth() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BoundedPipeline<Integer> pipeline = new BoundedPipeline<>(2, 1, i -> {
            entered.countDown();
            await(release);
        });
        try {
            assertTrue(pipeline.offer(1, 5, TimeUnit.SECONDS));
            await(entered);
            assertTrue(pipeline.offer(2, 5, TimeUnit.SECONDS));
            assertTrue(pipeline.offer(3, 5, TimeUnit.SECONDS));
            assertEquals(0, pipeline.remainingCapacity());
            assertFalse(pipeline.offer(4, 10, TimeUnit.MILLISECONDS));
            assertEquals(2, pipeline.queued());
        } finally {
            release.countDown();
            assertEquals(List.of(), pipeline.close(10, TimeUnit.SECONDS));
        }
    }

    @Test
    @Timeout(20)
    void closeStopsWorkersRejectsLaterOffersAndCountsHandlerFailures() throws Exception {
        BoundedPipeline<Integer> pipeline = new BoundedPipeline<>(4, 2, i -> {
            if (i == 2) {
                throw new IllegalStateException("bad item");
            }
        });
        for (int i = 1; i <= 3; i++) {
            assertTrue(pipeline.offer(i, 5, TimeUnit.SECONDS));
        }
        assertEquals(List.of(), pipeline.close(10, TimeUnit.SECONDS));
        assertFalse(pipeline.offer(9, 10, TimeUnit.MILLISECONDS));
        assertEquals(1, pipeline.handlerFailures());
    }

    @RepeatedTest(50)
    @Timeout(20)
    void producerBlockedOnAFullQueueIsInterruptible() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BoundedPipeline<Integer> pipeline = new BoundedPipeline<>(1, 1, i -> {
            entered.countDown();
            await(release);
        });
        AtomicReference<Throwable> outcome = new AtomicReference<>();
        CountDownLatch producerStarted = new CountDownLatch(1);
        Thread producer = new Thread(() -> {
            producerStarted.countDown();
            try {
                pipeline.offer(3, 30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                outcome.set(e);
            }
        }, "blocked-producer");
        try {
            assertTrue(pipeline.offer(1, 5, TimeUnit.SECONDS));
            await(entered);
            assertTrue(pipeline.offer(2, 5, TimeUnit.SECONDS));
            producer.start();
            await(producerStarted);
            producer.interrupt();
            producer.join(5_000);
            assertFalse(producer.isAlive());
            assertTrue(outcome.get() instanceof InterruptedException);
        } finally {
            release.countDown();
            pipeline.close(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void constructorRejectsNonPositiveSizes() {
        assertThrows(IllegalArgumentException.class, () -> new BoundedPipeline<Integer>(0, 1, i -> {}));
        assertThrows(IllegalArgumentException.class, () -> new BoundedPipeline<Integer>(1, 0, i -> {}));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void semaphoreLimitIsReachedAndNeverExceeded() throws Exception {
        int limit = 3;
        ConcurrencyLimiter limiter = new ConcurrencyLimiter(limit);
        CyclicBarrier group = new CyclicBarrier(limit);
        int tasks = 9;
        ExecutorService pool = Executors.newFixedThreadPool(tasks);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                Callable<Integer> inside = () -> {
                    group.await(5, TimeUnit.SECONDS);
                    return 1;
                };
                futures.add(pool.submit(() -> limiter.run(inside)));
            }
            for (Future<Integer> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            shutdown(pool);
        }
        assertEquals(limit, limiter.maxObserved());
        assertEquals(limit, limiter.availablePermits());
    }

    @Test
    @Timeout(20)
    void tryRunGivesUpWhenNoPermitAndReleasesPermitAfterFailure() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter(1);
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> holder = pool.submit(() -> limiter.run(() -> {
                inside.countDown();
                await(release);
                return 1;
            }));
            await(inside);
            Optional<Integer> none = limiter.tryRun(() -> 2, 20, TimeUnit.MILLISECONDS);
            assertTrue(none.isEmpty());
            release.countDown();
            assertEquals(1, holder.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            shutdown(pool);
        }
        assertThrows(IllegalStateException.class, () -> limiter.run(() -> {
            throw new IllegalStateException("task failed");
        }));
        assertEquals(1, limiter.availablePermits());
    }
}
