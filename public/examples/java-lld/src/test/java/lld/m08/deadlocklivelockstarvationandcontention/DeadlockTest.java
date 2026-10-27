package lld.m08.deadlocklivelockstarvationandcontention;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import lld.m08.deadlocklivelockstarvationandcontention.demo.CallbackUnderLockEvents;
import lld.m08.deadlocklivelockstarvationandcontention.demo.CyclicLocking;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DeadlockTest {

    private static void shutdown(ExecutorService pool) throws InterruptedException {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    /** Bounded diagnostic poll: the JVM offers no event for "a deadlock now exists". */
    private static long[] awaitDeadlock(ThreadMXBean mx, long timeoutNanos) {
        long deadline = System.nanoTime() + timeoutNanos;
        while (System.nanoTime() < deadline) {
            long[] ids = mx.findDeadlockedThreads();
            if (ids != null) {
                return ids;
            }
            LockSupport.parkNanos(1_000_000L);
        }
        return null;
    }

    @RepeatedTest(50)
    @Timeout(30)
    void oppositeOrderCreatesARealDeadlockTheJvmCanReportAndInterruptsCanBreak() throws Exception {
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        assumeTrue(mx.isSynchronizerUsageSupported());
        CyclicBarrier bothHoldFirst = new CyclicBarrier(2);
        CyclicLocking locking = new CyclicLocking(() -> {
            try {
                bothHoldFirst.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        AtomicInteger interrupted = new AtomicInteger();
        Thread t1 = new Thread(() -> runUntilInterrupted(locking::aThenB, interrupted), "cycle-1");
        Thread t2 = new Thread(() -> runUntilInterrupted(locking::bThenA, interrupted), "cycle-2");
        t1.start();
        t2.start();
        try {
            long[] ids = awaitDeadlock(mx, TimeUnit.SECONDS.toNanos(10));
            assertTrue(ids != null, "deadlock was not detected within the bound");
            List<Long> deadlocked = Arrays.stream(ids).boxed().toList();
            assertTrue(deadlocked.contains(t1.threadId()));
            assertTrue(deadlocked.contains(t2.threadId()));
            t1.interrupt();
            t1.join(5_000);
            t2.join(5_000);
            assertFalse(t1.isAlive());
            assertFalse(t2.isAlive());
            assertEquals(1, interrupted.get());
            assertFalse(locking.anyLockHeld());
        } finally {
            t1.interrupt();
            t2.interrupt();
            t1.join(5_000);
            t2.join(5_000);
        }
    }

    private interface InterruptibleTask {
        void run() throws InterruptedException;
    }

    private static void runUntilInterrupted(InterruptibleTask task, AtomicInteger interrupted) {
        try {
            task.run();
        } catch (InterruptedException e) {
            interrupted.incrementAndGet();
        }
    }

    @Test
    @Timeout(30)
    void rankOrderedLockingNeverCyclesUnderOppositeRequests() throws Exception {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        int[] shared = new int[1];
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> forward = pool.submit(() -> {
                for (int i = 0; i < 20_000; i++) {
                    LockOrdering.withBothOrdered(1, a, 2, b, () -> shared[0]++);
                }
            });
            Future<?> backward = pool.submit(() -> {
                for (int i = 0; i < 20_000; i++) {
                    LockOrdering.withBothOrdered(2, b, 1, a, () -> shared[0]++);
                }
            });
            forward.get(20, TimeUnit.SECONDS);
            backward.get(20, TimeUnit.SECONDS);
        } finally {
            shutdown(pool);
        }
        assertEquals(40_000, shared[0]);
        assertFalse(a.isLocked() || b.isLocked());
    }

    @RepeatedTest(50)
    @Timeout(20)
    void boundedTryLockGivesUpAndHoldsNothingWhenTheOtherLockIsBusy() throws Exception {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            b.lock();
            try {
                held.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                b.unlock();
            }
        }, "holder-of-b");
        holder.start();
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS));
            AtomicBoolean ran = new AtomicBoolean();
            assertFalse(LockOrdering.tryBoth(a, b, 3, 1, () -> ran.set(true)));
            assertFalse(ran.get());
            assertFalse(a.isLocked());
        } finally {
            release.countDown();
            holder.join(5_000);
        }
        AtomicBoolean ran = new AtomicBoolean();
        assertTrue(LockOrdering.tryBoth(a, b, 3, 1, () -> ran.set(true)));
        assertTrue(ran.get());
    }

    @Test
    @Timeout(30)
    void stripedCountersStayExactUnderConcurrentIncrementsAndMoves() throws Exception {
        LockOrdering.Striped striped = new LockOrdering.Striped(4);
        String[] keys = {"alpha", "beta", "gamma", "delta", "epsilon", "zeta"};
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int offset = t;
                work.add(pool.submit(() -> {
                    for (int i = 0; i < 5_000; i++) {
                        striped.increment(keys[(i + offset) % keys.length]);
                        striped.moveOne(keys[i % keys.length], keys[(i + 1 + offset) % keys.length]);
                    }
                }));
            }
            for (Future<?> future : work) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            shutdown(pool);
        }
        assertEquals(threads * 5_000L, striped.total());
        assertThrows(IllegalArgumentException.class, () -> new LockOrdering.Striped(0));
    }

    @Test
    void openCallReleasesTheLockBeforeListenersRunButCallbackUnderLockDoesNot() {
        OpenCallEvents<String> open = new OpenCallEvents<>();
        AtomicBoolean heldDuringOpen = new AtomicBoolean(true);
        open.subscribe(e -> heldDuringOpen.set(open.lockHeldByCurrentThread()));
        open.publish("event");
        assertFalse(heldDuringOpen.get());

        CallbackUnderLockEvents<String> broken = new CallbackUnderLockEvents<>();
        AtomicBoolean heldDuringBroken = new AtomicBoolean();
        broken.subscribe(e -> heldDuringBroken.set(broken.lockHeldByCurrentThread()));
        broken.publish("event");
        assertTrue(heldDuringBroken.get());
        assertFalse(broken.isLockedByAnyone());
    }

    @Test
    void listenerMayResubscribeDuringPublishWithoutSelfDeadlockInTheOpenCallVersion() {
        OpenCallEvents<String> open = new OpenCallEvents<>();
        AtomicInteger calls = new AtomicInteger();
        open.subscribe(e -> {
            calls.incrementAndGet();
            open.subscribe(x -> calls.incrementAndGet());
        });
        open.publish("one");
        assertEquals(1, calls.get());
        open.publish("two");
        assertEquals(3, calls.get());
    }
}
