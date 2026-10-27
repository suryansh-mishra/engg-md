package lld.m08.atomicscasandretryloops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicStampedReference;
import lld.m08.atomicscasandretryloops.RangeTracker.Range;
import lld.m08.atomicscasandretryloops.demo.TwoAtomicsInterval;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class AtomicsTest {
    private record Node(String label) {}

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

    @RepeatedTest(50)
    @Timeout(20)
    void readerBetweenTwoAtomicWritesSeesLowAboveHigh() throws Exception {
        CountDownLatch midway = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        TwoAtomicsInterval interval = new TwoAtomicsInterval(0, 5, () -> {
            midway.countDown();
            await(resume);
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = pool.submit(() -> interval.shiftUp(10));
            await(midway);
            assertEquals(10, interval.low());
            assertEquals(5, interval.high());
            resume.countDown();
            writer.get(5, TimeUnit.SECONDS);
            assertEquals(15, interval.high());
        } finally {
            resume.countDown();
            shutdown(pool);
        }
    }

    @Test
    @Timeout(30)
    void rangeTrackerKeepsMinAndMaxUnderContentionWithoutLocks() throws Exception {
        RangeTracker tracker = new RangeTracker(500);
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CyclicBarrier start = new CyclicBarrier(threads);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                long seed = 7 + t;
                work.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    Random random = new Random(seed);
                    for (int i = 0; i < 20_000; i++) {
                        tracker.record(random.nextInt(1_000));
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
        Range range = tracker.range();
        assertTrue(range.min() <= range.max());
        assertTrue(range.min() >= 0 && range.max() < 1_000);
        // With 80k draws from 0..999 both extremes are reached for these fixed seeds.
        assertEquals(0, range.min());
        assertEquals(999, range.max());
    }

    @Test
    void rangeConstructorRejectsABrokenPair() {
        assertThrows(IllegalArgumentException.class, () -> new Range(2, 1));
        assertEquals(1, new RangeTracker(3).record(3));
    }

    @Test
    void updateFunctionIsReappliedWhenAnotherWriterWinsTheRace() {
        AtomicReference<Integer> ref = new AtomicReference<>(0);
        AtomicInteger applications = new AtomicInteger();
        int result = ref.updateAndGet(current -> {
            if (applications.incrementAndGet() == 1) {
                ref.set(100); // another writer sneaks in during the first attempt
            }
            return current + 1;
        });
        assertEquals(2, applications.get());
        assertEquals(101, result);
    }

    @Test
    @Timeout(20)
    void compareAndSetCannotSeeAnAbaChangeButAStampCan() throws Exception {
        Node a = new Node("A");
        Node b = new Node("B");

        AtomicReference<Node> ref = new AtomicReference<>(a);
        Node observedByFirst = ref.get();
        Thread other = new Thread(() -> {
            ref.set(b);
            ref.set(a);
        }, "aba-writer");
        other.start();
        other.join(5_000);
        assertFalse(other.isAlive());
        assertTrue(ref.compareAndSet(observedByFirst, new Node("C")), "A->B->A is invisible to ==");

        AtomicStampedReference<Node> stamped = new AtomicStampedReference<>(a, 0);
        int[] stampHolder = new int[1];
        Node first = stamped.get(stampHolder);
        int firstStamp = stampHolder[0];
        Thread stampedOther = new Thread(() -> {
            stamped.set(b, 1);
            stamped.set(a, 2);
        }, "aba-stamped-writer");
        stampedOther.start();
        stampedOther.join(5_000);
        assertFalse(stampedOther.isAlive());
        assertFalse(stamped.compareAndSet(first, new Node("C"), firstStamp, firstStamp + 1));
        assertNotNull(stamped.getReference());
    }

    @Test
    @Timeout(30)
    void adderSumIsExactOnceWritersAreDone() throws Exception {
        HitStats stats = new HitStats();
        int threads = 4;
        int perThread = 25_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                work.add(pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        stats.hit("home");
                    }
                }));
            }
            for (Future<?> future : work) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            shutdown(pool);
        }
        assertEquals((long) threads * perThread, stats.sum("home"));
        assertEquals(0L, stats.sum("missing"));
    }
}
