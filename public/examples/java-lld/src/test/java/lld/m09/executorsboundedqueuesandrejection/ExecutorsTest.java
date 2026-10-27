package lld.m09.executorsboundedqueuesandrejection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lld.m09.executorsboundedqueuesandrejection.BoundedPools.RejectionRecorder;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class ExecutorsTest {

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

    /** Pool of one thread and one queue slot, with the running slot occupied by a latched task. */
    private static final class Saturated implements AutoCloseable {
        final ThreadPoolExecutor pool;
        final CountDownLatch release = new CountDownLatch(1);

        Saturated(RejectedExecutionHandler handler) {
            this.pool = BoundedPools.create("sat", 1, 1, 1, handler);
            CountDownLatch started = new CountDownLatch(1);
            pool.execute(() -> {
                started.countDown();
                await(release);
            });
            await(started);
        }

        @Override
        public void close() {
            release.countDown();
            assertTrue(BoundedPools.shutdownAndAwait(pool, 5, TimeUnit.SECONDS));
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void abortPolicyThrowsOnceTheQueueIsFullAndTheRunningTaskKeepsRunning() {
        try (Saturated s = new Saturated(new ThreadPoolExecutor.AbortPolicy())) {
            s.pool.execute(() -> {});
            assertEquals(0, s.pool.getQueue().remainingCapacity());
            assertThrows(RejectedExecutionException.class, () -> s.pool.execute(() -> {}));
            assertEquals(1, s.pool.getActiveCount());
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void recordingHandlerCountsEveryRejection() {
        RejectionRecorder recorder = new RejectionRecorder();
        try (Saturated s = new Saturated(recorder)) {
            s.pool.execute(() -> {});
            for (int i = 0; i < 3; i++) {
                assertThrows(RejectedExecutionException.class, () -> s.pool.execute(() -> {}));
            }
            assertEquals(3, recorder.rejected());
        }
    }

    @Test
    @Timeout(20)
    void poolGrowsBeyondCoreOnlyAfterTheQueueIsFull() {
        ThreadPoolExecutor pool = BoundedPools.create("grow", 1, 2, 1, new ThreadPoolExecutor.AbortPolicy());
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                firstStarted.countDown();
                await(release);
            });
            await(firstStarted);
            assertEquals(1, pool.getPoolSize());
            pool.execute(() -> {});
            assertEquals(1, pool.getPoolSize(), "queued, not grown");
            assertEquals(0, pool.getQueue().remainingCapacity());
            pool.execute(() -> {
                secondStarted.countDown();
                await(release);
            });
            await(secondStarted);
            assertEquals(2, pool.getPoolSize(), "queue was full, so the pool grew to max");
            assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}));
        } finally {
            release.countDown();
            assertTrue(BoundedPools.shutdownAndAwait(pool, 5, TimeUnit.SECONDS));
        }
    }

    @Test
    @Timeout(20)
    void callerRunsExecutesTheOverflowTaskOnTheSubmittingThread() {
        AtomicReference<String> ranOn = new AtomicReference<>();
        try (Saturated s = new Saturated(new ThreadPoolExecutor.CallerRunsPolicy())) {
            s.pool.execute(() -> {});
            s.pool.execute(() -> ranOn.set(Thread.currentThread().getName()));
            assertEquals(Thread.currentThread().getName(), ranOn.get());
        }
    }

    @Test
    @Timeout(20)
    void discardPolicyDropsTheOverflowTaskWithoutAnySignal() {
        AtomicBoolean ran = new AtomicBoolean();
        try (Saturated s = new Saturated(new ThreadPoolExecutor.DiscardPolicy())) {
            s.pool.execute(() -> {});
            s.pool.execute(() -> ran.set(true));
        }
        assertFalse(ran.get());
    }

    @Test
    @Timeout(20)
    void discardOldestDropsTheQueuedTaskAndKeepsTheNewOne() {
        AtomicBoolean oldRan = new AtomicBoolean();
        AtomicBoolean newRan = new AtomicBoolean();
        try (Saturated s = new Saturated(new ThreadPoolExecutor.DiscardOldestPolicy())) {
            s.pool.execute(() -> oldRan.set(true));
            s.pool.execute(() -> newRan.set(true));
        }
        assertFalse(oldRan.get());
        assertTrue(newRan.get());
    }

    @Test
    @Timeout(20)
    void shutdownLetsQueuedWorkFinishButRefusesNewWork() throws Exception {
        ThreadPoolExecutor pool = BoundedPools.create("orderly", 1, 1, 4, new ThreadPoolExecutor.AbortPolicy());
        AtomicInteger done = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        pool.execute(() -> {
            started.countDown();
            await(release);
            done.incrementAndGet();
        });
        await(started);
        pool.execute(done::incrementAndGet);
        pool.execute(done::incrementAndGet);
        pool.shutdown();
        assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}));
        release.countDown();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(3, done.get());
    }

    @RepeatedTest(50)
    @Timeout(20)
    void shutdownNowInterruptsTheRunnerAndReturnsTheUnstartedTasks() throws Exception {
        ThreadPoolExecutor pool = BoundedPools.create("forced", 1, 1, 4, new ThreadPoolExecutor.AbortPolicy());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean sawInterrupt = new AtomicBoolean();
        pool.execute(() -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                sawInterrupt.set(true);
            } finally {
                ended.countDown();
            }
        });
        await(started);
        pool.execute(() -> {});
        pool.execute(() -> {});
        List<Runnable> unstarted = pool.shutdownNow();
        assertEquals(2, unstarted.size());
        await(ended);
        assertTrue(sawInterrupt.get());
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    void workerThreadsAreNamedDaemons() throws Exception {
        ThreadPoolExecutor pool = BoundedPools.create("orders", 1, 1, 1, new ThreadPoolExecutor.AbortPolicy());
        AtomicReference<String> name = new AtomicReference<>();
        AtomicBoolean daemon = new AtomicBoolean();
        CountDownLatch ran = new CountDownLatch(1);
        pool.execute(() -> {
            name.set(Thread.currentThread().getName());
            daemon.set(Thread.currentThread().isDaemon());
            ran.countDown();
        });
        await(ran);
        assertTrue(BoundedPools.shutdownAndAwait(pool, 5, TimeUnit.SECONDS));
        assertEquals("orders-1", name.get());
        assertTrue(daemon.get());
    }

    @Test
    void fixedThreadPoolFactoryQueueIsEffectivelyUnbounded() {
        // Observation on the JDK that ran this test; the API documents "unbounded queue".
        ThreadPoolExecutor pool = (ThreadPoolExecutor) Executors.newFixedThreadPool(2);
        try {
            assertEquals(Integer.MAX_VALUE, pool.getQueue().remainingCapacity());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(20)
    void cancelledScheduledTasksStayQueuedUnlessRemoveOnCancelIsSet() {
        ScheduledThreadPoolExecutor retained = new ScheduledThreadPoolExecutor(1, BoundedPools.namedDaemonThreads("keep"));
        ScheduledThreadPoolExecutor removing = new ScheduledThreadPoolExecutor(1, BoundedPools.namedDaemonThreads("drop"));
        removing.setRemoveOnCancelPolicy(true);
        try {
            ScheduledFuture<?> a = retained.schedule(() -> {}, 1, TimeUnit.HOURS);
            ScheduledFuture<?> b = removing.schedule(() -> {}, 1, TimeUnit.HOURS);
            assertTrue(a.cancel(false));
            assertTrue(b.cancel(false));
            assertEquals(1, retained.getQueue().size());
            assertEquals(0, removing.getQueue().size());
        } finally {
            retained.shutdownNow();
            removing.shutdownNow();
        }
    }
}
