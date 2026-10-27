package lld.m09.interruptioncancellationandtimeouts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lld.m09.interruptioncancellationandtimeouts.TimeoutRunner.Result;
import lld.m09.interruptioncancellationandtimeouts.TimeoutRunner.Status;
import lld.m09.interruptioncancellationandtimeouts.demo.SwallowingAwait;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class CancellationTest {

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
    void swallowingErasesTheInterruptButRestoringKeepsItVisible() {
        CountDownLatch never = new CountDownLatch(1);
        try {
            Thread.currentThread().interrupt();
            assertFalse(SwallowingAwait.await(never, 1, TimeUnit.SECONDS));
            assertFalse(Thread.currentThread().isInterrupted(), "swallowed: the request is gone");

            Thread.currentThread().interrupt();
            assertFalse(InterruptPolicies.awaitRestoringStatus(never, 1, TimeUnit.SECONDS));
            assertTrue(Thread.currentThread().isInterrupted(), "restored: the owner can still see it");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void propagatingClearsTheStatusAndThrows() {
        CountDownLatch never = new CountDownLatch(1);
        try {
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> InterruptPolicies.awaitOrThrow(never, 1, TimeUnit.SECONDS));
            assertFalse(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void nonCancellableRegionFinishesItsWaitThenReassertsTheInterrupt() {
        CountDownLatch open = new CountDownLatch(0);
        try {
            Thread.currentThread().interrupt();
            assertTrue(InterruptPolicies.awaitUninterruptibly(open, 1, TimeUnit.SECONDS));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void consumerStopsPromptlyOnInterruptAfterProcessingWhatWasQueued() throws Exception {
        BlockingQueue<Integer> queue = new LinkedBlockingQueue<>();
        CountDownLatch three = new CountDownLatch(3);
        CancellableConsumer<Integer> consumer = new CancellableConsumer<>("cancel-consumer", queue, i -> three.countDown());
        queue.add(1);
        queue.add(2);
        queue.add(3);
        await(three);
        assertTrue(consumer.stop(5, TimeUnit.SECONDS));
        assertEquals(3, consumer.processed());
        assertTrue(consumer.exitedByInterrupt());
    }

    @Test
    @Timeout(20)
    void cancelFalseLeavesARunningTaskAloneButCancelTrueInterruptsIt() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (boolean mayInterrupt : new boolean[] {false, true}) {
                CountDownLatch started = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                CountDownLatch ended = new CountDownLatch(1);
                AtomicBoolean sawInterrupt = new AtomicBoolean();
                Future<?> future = pool.submit(() -> {
                    started.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        sawInterrupt.set(true);
                    } finally {
                        ended.countDown();
                    }
                });
                await(started);
                assertTrue(future.cancel(mayInterrupt));
                assertTrue(future.isCancelled());
                assertThrows(CancellationException.class, () -> future.get());
                if (mayInterrupt) {
                    await(ended);
                } else {
                    assertEquals(1, ended.getCount(), "cancel(false) must not stop a running task");
                    release.countDown();
                    await(ended);
                }
                assertEquals(mayInterrupt, sawInterrupt.get());
            }
        } finally {
            shutdown(pool);
        }
    }

    @Test
    @Timeout(20)
    void cancelledQueuedTaskNeverRuns() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch blockerStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean ran = new AtomicBoolean();
        try {
            pool.submit(() -> {
                blockerStarted.countDown();
                await(release);
            });
            await(blockerStarted);
            Future<?> queued = pool.submit(() -> ran.set(true));
            assertTrue(queued.cancel(false));
            release.countDown();
        } finally {
            release.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertFalse(ran.get());
    }

    @RepeatedTest(50)
    @Timeout(20)
    void timeoutRunnerReportsStoppedForAnInterruptibleTask() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch never = new CountDownLatch(1);
            Result<Integer> result = TimeoutRunner.call(pool, () -> {
                never.await();
                return 1;
            }, 10, 5_000, TimeUnit.MILLISECONDS);
            assertEquals(Status.TIMED_OUT_STOPPED, result.status());
            assertNull(result.value());
        } finally {
            shutdown(pool);
        }
    }

    @Test
    @Timeout(20)
    void timeoutRunnerAdmitsAStillRunningTaskThatIgnoresInterrupts() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        try {
            Result<Integer> result = TimeoutRunner.call(pool, () -> {
                try {
                    InterruptPolicies.awaitUninterruptibly(release, 10, TimeUnit.SECONDS);
                    return 1;
                } finally {
                    Thread.interrupted();
                    ended.countDown();
                }
            }, 500, 30, TimeUnit.MILLISECONDS);
            assertEquals(Status.TIMED_OUT_STILL_RUNNING, result.status());
        } finally {
            release.countDown();
            await(ended);
            shutdown(pool);
        }
    }

    @Test
    @Timeout(20)
    void timeoutRunnerReturnsTheValueAndNeverStartsAnAbandonedQueuedTask() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch blockerStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean ran = new AtomicBoolean();
        try {
            assertEquals(7, TimeoutRunner.call(pool, () -> 7, 5, 5, TimeUnit.SECONDS).value());
            pool.submit(() -> {
                blockerStarted.countDown();
                await(release);
            });
            await(blockerStarted);
            Result<Boolean> queued = TimeoutRunner.call(pool, () -> {
                ran.set(true);
                return true;
            }, 10, 5, TimeUnit.MILLISECONDS);
            assertEquals(Status.TIMED_OUT_STOPPED, queued.status());
        } finally {
            release.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertFalse(ran.get());
    }
}
