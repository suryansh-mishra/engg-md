package lld.m11.conditionalupdatesversioningandlocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.m11.conditionalupdatesversioningandlocks.NoOverlapBookings.Booking;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class CompetingWritersTest {

    private static <T> List<T> all(List<Future<T>> futures) throws Exception {
        List<T> results = new ArrayList<>();
        for (Future<T> f : futures) {
            results.add(f.get(10, TimeUnit.SECONDS));
        }
        return results;
    }

    @Test
    void compareAndSetAppliesOnlyAtTheExpectedVersion() {
        VersionedStore<String, Integer> store = new VersionedStore<>();
        store.create("k", 10);
        assertTrue(store.compareAndSet("k", 0, 99).isEmpty());
        assertTrue(store.compareAndSet("missing", 1, 99).isEmpty());
        Versioned<Integer> updated = store.compareAndSet("k", 1, 11).orElseThrow();
        assertEquals(new Versioned<>(11, 2), updated);
        assertTrue(store.compareAndSet("k", 1, 12).isEmpty(), "stale version: zero rows affected");
        assertEquals(new Versioned<>(11, 2), store.get("k").orElseThrow());
    }

    @Test
    void createIsRejectedWhenTheKeyExistsLikeAUniqueConstraint() {
        VersionedStore<String, Integer> store = new VersionedStore<>();
        store.create("k", 1);
        assertThrows(VersionedStore.DuplicateKeyException.class, () -> store.create("k", 2));
        assertEquals(1, store.get("k").orElseThrow().value());
    }

    @RepeatedTest(50)
    void twoWritersReadingTheSameVersionExactlyOneWinsAndTheLoserRetriesOnFreshData() throws Exception {
        VersionedStore<String, Integer> store = new VersionedStore<>();
        store.create("counter", 0);
        RetryingUpdater updater = new RetryingUpdater(5);
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);
        AtomicInteger firstAttempts = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> updater.update(store, "counter", value -> {
                    if (firstAttempts.incrementAndGet() <= 2) {
                        try {
                            bothHaveRead.await(5, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    return value + 1;
                })));
            }
            List<Integer> attempts = all(futures);
            assertEquals(2, store.get("counter").orElseThrow().value(), "both increments survived");
            assertEquals(3, store.get("counter").orElseThrow().version());
            assertEquals(List.of(1, 2), attempts.stream().sorted().toList(), "one winner, one retry");
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void blindOverwriteLosesAnUpdateWhereTheVersionedPathDoesNot() throws Exception {
        VersionedStore<String, Integer> store = new VersionedStore<>();
        store.create("counter", 0);
        CyclicBarrier bothHaveRead = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    int read = store.get("counter").orElseThrow().value();
                    bothHaveRead.await(5, TimeUnit.SECONDS);
                    store.unconditionalPut("counter", read + 1);
                    return read;
                }));
            }
            all(futures);
            assertEquals(1, store.get("counter").orElseThrow().value(), "two increments, one survived: lost update");
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void manyWritersWithBoundedRetriesNeverLoseAnIncrement() throws Exception {
        VersionedStore<String, Integer> store = new VersionedStore<>();
        store.create("counter", 0);
        int writers = 8;
        int increments = 300;
        RetryingUpdater updater = new RetryingUpdater(100_000);
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();
            for (int w = 0; w < writers; w++) {
                futures.add(pool.submit(() -> {
                    go.await(5, TimeUnit.SECONDS);
                    int conflicts = 0;
                    for (int i = 0; i < increments; i++) {
                        conflicts += updater.update(store, "counter", v -> v + 1) - 1;
                    }
                    return conflicts;
                }));
            }
            go.countDown();
            all(futures);
            assertEquals(writers * increments, store.get("counter").orElseThrow().value());
            assertEquals(writers * increments + 1L, store.get("counter").orElseThrow().version());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void retryBudgetIsBoundedAndExhaustionIsAnExplicitFailure() {
        VersionedStore<String, Integer> store = new VersionedStore<>();
        store.create("k", 0);
        RetryingUpdater updater = new RetryingUpdater(3);
        AtomicInteger runs = new AtomicInteger();
        RetryingUpdater.RetriesExhaustedException e = assertThrows(RetryingUpdater.RetriesExhaustedException.class,
                () -> updater.update(store, "k", v -> {
                    runs.incrementAndGet();
                    store.unconditionalPut("k", v + 100);
                    return v + 1;
                }));
        assertEquals(3, runs.get());
        assertTrue(e.getMessage().contains("3 conflicting attempts"));
        assertThrows(IllegalArgumentException.class, () -> new RetryingUpdater(0));
    }

    @RepeatedTest(50)
    void pessimisticRowLocksConserveMoneyAndOppositeTransfersDoNotDeadlockBecauseOfLockOrdering() throws Exception {
        RowLockedBalances balances = new RowLockedBalances(Map.of("a", 2_000L, "b", 2_000L), 5_000);
        // each balance covers all rounds, so one thread running ahead of the other cannot hit insufficient funds
        int rounds = 2_000;
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Void>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < rounds; i++) {
                    balances.transfer("a", "b", 1);
                }
                return null;
            }));
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                for (int i = 0; i < rounds; i++) {
                    balances.transfer("b", "a", 1);
                }
                return null;
            }));
            all(futures);
            assertEquals(4_000, balances.total());
            assertEquals(2_000, balances.balance("a"));
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void exactlyOneOfManyConcurrentBookingsOfTheSameSlotIsAccepted() throws Exception {
        NoOverlapBookings bookings = new NoOverlapBookings();
        int contenders = 8;
        CyclicBarrier start = new CyclicBarrier(contenders);
        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < contenders; i++) {
                int offset = i;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        bookings.book(new Booking("room-1", 10 + offset % 2, 12 + offset % 3));
                        return true;
                    } catch (NoOverlapBookings.OverlapException conflict) {
                        return false;
                    }
                }));
            }
            long winners = all(futures).stream().filter(b -> b).count();
            assertEquals(1, winners);
            assertEquals(1, bookings.size());
        } finally {
            pool.shutdownNow();
        }
        NoOverlapBookings adjacent = new NoOverlapBookings();
        adjacent.book(new Booking("r", 10, 12));
        adjacent.book(new Booking("r", 12, 14));
        adjacent.book(new Booking("other", 10, 12));
        assertEquals(3, adjacent.size(), "half-open intervals: touching is not overlapping, other rooms are independent");
        assertThrows(NoOverlapBookings.OverlapException.class, () -> adjacent.book(new Booking("r", 11, 13)));
    }
}
