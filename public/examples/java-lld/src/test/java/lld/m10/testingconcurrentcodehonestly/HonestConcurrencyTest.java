package lld.m10.testingconcurrentcodehonestly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import lld.m10.testingconcurrentcodehonestly.ConcurrentHarness.HarnessFailure;
import lld.m10.testingconcurrentcodehonestly.demo.CheckThenActSeatMap;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class HonestConcurrencyTest {
    private static final Duration LIMIT = Duration.ofSeconds(10);

    /** Both bookers must be inside the check-to-act window together; a missing partner fails loudly. */
    private static Runnable rendezvousOfTwo() {
        CyclicBarrier barrier = new CyclicBarrier(2);
        return () -> {
            try {
                barrier.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted at rendezvous", e);
            } catch (BrokenBarrierException | TimeoutException e) {
                throw new IllegalStateException("second booker never arrived", e);
            }
        };
    }

    private static List<Callable<Boolean>> twoBookers(SeatMap map) {
        return List.of(() -> map.book(7, "ann"), () -> map.book(7, "bob"));
    }

    @RepeatedTest(50)
    void forcedInterleavingMakesTheBrokenMapDoubleBookEveryTime() {
        SeatMap broken = new CheckThenActSeatMap(rendezvousOfTwo());
        List<Boolean> results = ConcurrentHarness.runAll(twoBookers(broken), LIMIT);
        assertEquals(List.of(true, true), results, "both callers were told they own seat 7");
        assertTrue(broken.ownerOf(7).equals("ann") || broken.ownerOf(7).equals("bob"));
    }

    @RepeatedTest(50)
    void theFixedMapGivesExactlyOneWinnerWhateverTheInterleaving() {
        SeatMap fixed = new ConcurrentSeatMap();
        List<Boolean> results = ConcurrentHarness.runAll(twoBookers(fixed), LIMIT);
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        String owner = fixed.ownerOf(7);
        assertEquals(results.get(0) ? "ann" : "bob", owner);
    }

    @Test
    void stressOfTheFixedMapChecksTheInvariantAfterTheThreadsJoin() {
        int seats = 200;
        int threads = 8;
        for (int round = 0; round < 100; round++) {
            SeatMap map = new ConcurrentSeatMap();
            List<Callable<Set<Integer>>> tasks = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                String customer = "c" + t;
                tasks.add(() -> {
                    Set<Integer> won = new HashSet<>();
                    for (int seat = 0; seat < seats; seat++) {
                        if (map.book(seat, customer)) {
                            won.add(seat);
                        }
                    }
                    return won;
                });
            }
            List<Set<Integer>> wins = ConcurrentHarness.runAll(tasks, LIMIT);
            Set<Integer> union = new HashSet<>();
            int total = 0;
            for (int t = 0; t < threads; t++) {
                total += wins.get(t).size();
                union.addAll(wins.get(t));
                for (int seat : wins.get(t)) {
                    assertEquals("c" + t, map.ownerOf(seat));
                }
            }
            assertEquals(seats, total, "each seat won exactly once");
            assertEquals(seats, union.size());
        }
    }

    @Test
    void harnessSurfacesTaskExceptionsInsteadOfLosingThem() {
        List<Callable<Integer>> tasks = List.of(() -> 1, () -> {
            throw new IllegalStateException("boom");
        });
        HarnessFailure failure = assertThrows(HarnessFailure.class, () -> ConcurrentHarness.runAll(tasks, LIMIT));
        assertTrue(failure.getCause() instanceof IllegalStateException);
        assertEquals("boom", failure.getCause().getMessage());
    }

    @Test
    void cleanupTimeoutDoesNotReplaceTheTaskFailure() throws Exception {
        IllegalStateException original = new IllegalStateException("original task failure");
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        List<Callable<Integer>> tasks = List.of(() -> {
            assertTrue(running.await(5, TimeUnit.SECONDS));
            throw original;
        }, () -> {
            boolean interrupted = false;
            running.countDown();
            try {
                while (true) {
                    try {
                        release.await();
                        return 0;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
                exited.countDown();
            }
        });
        try {
            HarnessFailure failure = assertThrows(HarnessFailure.class,
                    () -> ConcurrentHarness.runAll(tasks, LIMIT));
            assertSame(original, failure.getCause());
            assertEquals(1, failure.getSuppressed().length);
            assertEquals("threads did not stop after interrupt", failure.getSuppressed()[0].getMessage());
        } finally {
            release.countDown();
            assertTrue(exited.await(5, TimeUnit.SECONDS), "test worker must not leak");
        }
    }

    @Test
    void interruptedCleanupIsReportedWithoutLosingTheCallerInterrupt() {
        Thread.currentThread().interrupt();
        try {
            HarnessFailure failure = assertThrows(HarnessFailure.class,
                    () -> ConcurrentHarness.runAll(List.of(() -> 1), LIMIT));
            assertTrue(failure.getCause() instanceof InterruptedException);
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, failure.getSuppressed().length);
            assertTrue(failure.getSuppressed()[0].getCause() instanceof InterruptedException);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void harnessTimesOutAndInterruptsAStuckTaskInsteadOfHanging() {
        CountDownLatch neverOpened = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicBoolean sawInterrupt = new AtomicBoolean();
        List<Callable<Integer>> tasks = List.of(() -> {
            try {
                neverOpened.await();
            } catch (InterruptedException e) {
                sawInterrupt.set(true);
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
            return 0;
        });
        HarnessFailure failure = assertThrows(HarnessFailure.class, () -> ConcurrentHarness.runAll(tasks, Duration.ofMillis(300)));
        assertTrue(failure.getCause() instanceof TimeoutException);
        assertEquals(0, interrupted.getCount(), "the stuck task was interrupted before the failure was reported");
        assertTrue(sawInterrupt.get());
        assertFalse(neverOpened.getCount() == 0);
    }
}
