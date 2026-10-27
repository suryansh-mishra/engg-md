package lld.m08.raceconditionscheckthenactandreadmodifywrite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;
import lld.m08.raceconditionscheckthenactandreadmodifywrite.demo.BrokenInventory;
import lld.m08.raceconditionscheckthenactandreadmodifywrite.demo.SplitLockCounter;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class RaceConditionsTest {

    private static Runnable rendezvous(CyclicBarrier barrier) {
        return () -> {
            try {
                barrier.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted at rendezvous", e);
            } catch (BrokenBarrierException | TimeoutException e) {
                throw new IllegalStateException("rendezvous failed", e);
            }
        };
    }

    /** Runs both tasks on separate threads, starting together, and returns their results. */
    private static List<Boolean> runBoth(IntSupplier first, IntSupplier second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Boolean>> futures = new ArrayList<>();
            for (IntSupplier task : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return task.getAsInt() > 0;
                }));
            }
            go.countDown();
            List<Boolean> results = new ArrayList<>();
            for (Future<Boolean> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void brokenReserveOversellsWhenBothThreadsCheckBeforeEitherActs() throws Exception {
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        BrokenInventory inventory = new BrokenInventory(100, rendezvous(bothChecked));
        List<Boolean> results = runBoth(() -> inventory.reserve(80) ? 1 : 0, () -> inventory.reserve(80) ? 1 : 0);
        assertEquals(List.of(true, true), results);
        assertEquals(-60, inventory.remaining());
    }

    @RepeatedTest(50)
    @Timeout(20)
    void fixedReserveAcceptsExactlyOneOfTwoCompetingRequests() throws Exception {
        Inventory inventory = new Inventory(100);
        List<Boolean> results = runBoth(() -> inventory.reserve(80) ? 1 : 0, () -> inventory.reserve(80) ? 1 : 0);
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(20, inventory.available());
    }

    @RepeatedTest(50)
    @Timeout(20)
    void splitLockCounterLosesAnUpdateWithEveryAccessSynchronized() throws Exception {
        CyclicBarrier bothRead = new CyclicBarrier(2);
        SplitLockCounter counter = new SplitLockCounter(rendezvous(bothRead));
        runBoth(() -> {
            counter.increment();
            return 1;
        }, () -> {
            counter.increment();
            return 1;
        });
        assertEquals(1, counter.get());
    }

    @Test
    @Timeout(20)
    void safeCounterCountsEveryIncrementFromManyThreads() throws Exception {
        SafeCounter counter = new SafeCounter();
        int threads = 4;
        int perThread = 5_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    for (int n = 0; n < perThread; n++) {
                        counter.incrementAndGet();
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(threads * perThread, counter.get());
    }

    @Test
    void inventoryRejectsInvalidQuantitiesAndOverRelease() {
        Inventory inventory = new Inventory(5);
        assertThrows(IllegalArgumentException.class, () -> inventory.reserve(0));
        assertThrows(IllegalStateException.class, () -> inventory.release(1));
        assertTrue(inventory.reserve(5));
        assertFalse(inventory.reserve(1));
        inventory.release(5);
        assertEquals(5, inventory.available());
    }
}
