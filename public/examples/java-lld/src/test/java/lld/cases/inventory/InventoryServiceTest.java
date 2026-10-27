package lld.cases.inventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import lld.cases.inventory.demo.UnguardedInventory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InventoryServiceTest {
    private static final Duration TTL = Duration.ofMinutes(5);

    private MutableClock clock;
    private InventoryService inventory;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2030-01-01T00:00:00Z"));
        inventory = new InventoryService(clock);
        inventory.adjust("apple", 5);
        inventory.adjust("pear", 1);
    }

    private static ReservationLine line(String sku, int quantity) {
        return new ReservationLine(sku, quantity);
    }

    @Test
    void reserveReducesAvailableButNotOnHand() {
        inventory.reserve(List.of(line("apple", 2)), TTL);

        StockLevel level = inventory.stockLevel("apple");
        assertEquals(5, level.onHand());
        assertEquals(2, level.reserved());
        assertEquals(3, level.available());
        inventory.assertInvariants();
    }

    @Test
    void multiSkuReserveIsAllOrNothing() {
        InsufficientStockException failure = assertThrows(InsufficientStockException.class,
                () -> inventory.reserve(List.of(line("apple", 2), line("pear", 2)), TTL));

        assertEquals("pear", failure.sku());
        assertEquals(2, failure.requested());
        assertEquals(1, failure.available());
        assertEquals(0, inventory.stockLevel("apple").reserved(), "apple must not stay reserved");
        inventory.assertInvariants();
    }

    @Test
    void duplicateSkuInOneRequestIsRejectedNotMerged() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> inventory.reserve(List.of(line("apple", 1), line("apple", 1)), TTL));

        assertTrue(failure.getMessage().contains("apple"));
        assertEquals(0, inventory.stockLevel("apple").reserved());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void nonPositiveQuantityIsRejected(int quantity) {
        assertThrows(IllegalArgumentException.class, () -> line("apple", quantity));
    }

    @Test
    void invalidRequestsAreRejectedBeforeAnyStateChanges() {
        assertThrows(IllegalArgumentException.class, () -> inventory.reserve(List.of(), TTL));
        assertThrows(IllegalArgumentException.class, () -> inventory.reserve(List.of(line("apple", 1)), Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> inventory.reserve(List.of(line("apple", 1)), null));
        assertThrows(UnknownSkuException.class, () -> inventory.reserve(List.of(line("apple", 1), line("ghost", 1)), TTL));
        assertEquals(0, inventory.stockLevel("apple").reserved());
    }

    @Test
    void commitConsumesOnHandAndReleaseRestoresAvailability() {
        Reservation first = inventory.reserve(List.of(line("apple", 2)), TTL);
        Reservation second = inventory.reserve(List.of(line("apple", 3)), TTL);

        assertEquals(ReservationStatus.COMMITTED, inventory.commit(first.id()).status());
        assertTrue(inventory.release(second.id()));

        StockLevel level = inventory.stockLevel("apple");
        assertEquals(3, level.onHand());
        assertEquals(0, level.reserved());
        inventory.assertInvariants();
    }

    @Test
    void illegalTransitionsAreRejectedAndReleaseIsIdempotent() {
        Reservation reservation = inventory.reserve(List.of(line("apple", 1)), TTL);

        assertTrue(inventory.release(reservation.id()));
        assertFalse(inventory.release(reservation.id()), "second release is a no-op");
        ReservationStateException failure =
                assertThrows(ReservationStateException.class, () -> inventory.commit(reservation.id()));
        assertEquals(ReservationStatus.RELEASED, failure.status());

        Reservation committed = inventory.reserve(List.of(line("apple", 1)), TTL);
        inventory.commit(committed.id());
        assertThrows(ReservationStateException.class, () -> inventory.release(committed.id()));
        assertThrows(ReservationStateException.class, () -> inventory.commit(committed.id()));
        assertThrows(UnknownReservationException.class, () -> inventory.commit(new ReservationId(999)));
    }

    @Test
    void deadlineIsStrictCommitOneNanoBeforeSucceedsAtDeadlineFails() {
        Reservation early = inventory.reserve(List.of(line("apple", 1)), Duration.ofSeconds(10));
        Reservation late = inventory.reserve(List.of(line("apple", 1)), Duration.ofSeconds(10));

        clock.advance(Duration.ofSeconds(10).minusNanos(1));
        assertEquals(ReservationStatus.COMMITTED, inventory.commit(early.id()).status());

        clock.advance(Duration.ofNanos(1));
        assertThrows(ReservationExpiredException.class, () -> inventory.commit(late.id()));
        assertEquals(ReservationStatus.EXPIRED, inventory.reservation(late.id()).orElseThrow().status());
        assertEquals(0, inventory.stockLevel("apple").reserved());
        inventory.assertInvariants();
    }

    @Test
    void shortageTriggersOneReclaimOfExpiredHoldsBeforeFailing() {
        inventory.reserve(List.of(line("pear", 1)), Duration.ofMinutes(1));
        assertThrows(InsufficientStockException.class, () -> inventory.reserve(List.of(line("pear", 1)), TTL));

        clock.advance(Duration.ofMinutes(1));
        Reservation reclaimed = inventory.reserve(List.of(line("pear", 1)), TTL);

        assertEquals(ReservationStatus.ACTIVE, reclaimed.status());
        inventory.assertInvariants();
    }

    @Test
    void sweepExpiresOnlyDueReservationsAndForgetDropsTerminalOnes() {
        Reservation shortLived = inventory.reserve(List.of(line("apple", 1)), Duration.ofSeconds(5));
        Reservation longLived = inventory.reserve(List.of(line("apple", 1)), Duration.ofHours(1));

        clock.advance(Duration.ofSeconds(5));
        assertEquals(1, inventory.expireDue());
        assertEquals(0, inventory.expireDue(), "sweep is idempotent");
        assertEquals(1, inventory.forgetTerminal());

        assertTrue(inventory.reservation(shortLived.id()).isEmpty());
        assertEquals(ReservationStatus.ACTIVE, inventory.reservation(longLived.id()).orElseThrow().status());
    }

    @Test
    void adjustCannotTakeOnHandBelowReserved() {
        inventory.reserve(List.of(line("apple", 4)), TTL);

        assertThrows(InsufficientStockException.class, () -> inventory.adjust("apple", -2));
        inventory.adjust("apple", -1);
        assertEquals(4, inventory.stockLevel("apple").onHand());
        assertThrows(UnknownSkuException.class, () -> inventory.adjust("ghost", -1));
    }

    @Test
    void locksAreTakenInAscendingSkuOrderRegardlessOfRequestOrder() {
        inventory.adjust("zebra", 3);
        inventory.adjust("mango", 3);
        List<String> order = new CopyOnWriteArrayList<>();
        InventoryObserver recorder = new InventoryObserver() {
            @Override
            public void beforeLock(String sku) {
                order.add(sku);
            }
        };
        InventoryService observed = new InventoryService(clock, recorder);
        observed.adjust("zebra", 3);
        observed.adjust("mango", 3);
        observed.adjust("apple", 3);

        observed.reserve(List.of(line("zebra", 1), line("apple", 1), line("mango", 1)), TTL);

        assertEquals(List.of("apple", "mango", "zebra"), order);
    }

    @Test
    @Timeout(30)
    void forcedInterleavingCannotOversellLastUnit() throws Exception {
        CountDownLatch aHoldsLock = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        CountDownLatch bIsContending = new CountDownLatch(1);
        InventoryObserver script = new InventoryObserver() {
            @Override
            public void beforeLock(String sku) {
                if (Thread.currentThread().getName().equals("reserver-b")) {
                    bIsContending.countDown();
                }
            }

            @Override
            public void afterLock(String sku) {
                if (Thread.currentThread().getName().equals("reserver-a")) {
                    aHoldsLock.countDown();
                    await(releaseA);
                }
            }
        };
        InventoryService scripted = new InventoryService(clock, script);
        scripted.adjust("last", 1);
        ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
            Thread t = new Thread(runnable);
            t.setDaemon(true);
            return t;
        });
        try {
            Future<Reservation> a = pool.submit(namedAs("reserver-a", () -> scripted.reserve(List.of(line("last", 1)), TTL)));
            await(aHoldsLock);
            Future<Reservation> b = pool.submit(namedAs("reserver-b", () -> scripted.reserve(List.of(line("last", 1)), TTL)));
            await(bIsContending);
            releaseA.countDown();

            assertEquals(ReservationStatus.ACTIVE, a.get(5, TimeUnit.SECONDS).status());
            ExecutionException lost = assertThrows(ExecutionException.class, () -> b.get(5, TimeUnit.SECONDS));
            assertTrue(lost.getCause() instanceof InsufficientStockException);
            assertEquals(0, scripted.stockLevel("last").available());
            scripted.assertInvariants();
        } finally {
            releaseA.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void unguardedDemoOversellsWhenInterleavingIsForced() throws Exception {
        UnguardedInventory broken = new UnguardedInventory();
        broken.stock("last", 1);
        CountDownLatch aChecked = new CountDownLatch(1);
        CountDownLatch bFinished = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = pool.submit(() -> broken.reserve("last", 1, () -> {
                aChecked.countDown();
                await(bFinished);
            }));
            await(aChecked);
            Future<Boolean> b = pool.submit(() -> broken.reserve("last", 1, () -> { }));
            assertTrue(b.get(5, TimeUnit.SECONDS));
            bFinished.countDown();
            assertTrue(a.get(5, TimeUnit.SECONDS));

            assertEquals(-1, broken.available("last"), "both callers passed the check: documented oversell");
        } finally {
            bFinished.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void concurrentMultiSkuReservesNeverOversellOrDeadlock() throws Exception {
        InventoryService shared = new InventoryService(clock);
        shared.adjust("a", 10);
        shared.adjust("b", 10);
        int threads = 16;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                List<ReservationLine> request = i % 2 == 0
                        ? List.of(line("a", 1), line("b", 1))
                        : List.of(line("b", 1), line("a", 1));
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        shared.reserve(request, TTL);
                        return true;
                    } catch (InsufficientStockException expected) {
                        return false;
                    }
                }));
            }
            int successes = 0;
            for (Future<Boolean> result : results) {
                if (result.get(10, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
            assertEquals(10, successes);
            assertEquals(10, shared.stockLevel("a").reserved());
            assertEquals(10, shared.stockLevel("b").reserved());
            shared.assertInvariants();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void seededRandomOperationsKeepInvariants() {
        long seed = 20301L;
        SplittableRandom random = new SplittableRandom(seed);
        String[] skus = {"s1", "s2", "s3", "s4"};
        for (String sku : skus) {
            inventory.adjust(sku, 6);
        }
        List<ReservationId> open = new ArrayList<>();
        for (int step = 0; step < 2000; step++) {
            String context = "seed=" + seed + " step=" + step;
            switch (random.nextInt(5)) {
                case 0, 1 -> {
                    List<ReservationLine> request = new ArrayList<>();
                    List<String> pool = new ArrayList<>(List.of(skus));
                    Collections.shuffle(pool, new java.util.Random(random.nextLong()));
                    int lineCount = 1 + random.nextInt(3);
                    for (int i = 0; i < lineCount; i++) {
                        request.add(line(pool.get(i), 1 + random.nextInt(3)));
                    }
                    try {
                        open.add(inventory.reserve(request, Duration.ofSeconds(1 + random.nextInt(30))).id());
                    } catch (InsufficientStockException expected) {
                        // a refused reserve must leave state untouched; the invariant check below proves it
                    }
                }
                case 2 -> {
                    if (!open.isEmpty()) {
                        try {
                            inventory.commit(open.remove(random.nextInt(open.size())));
                        } catch (ReservationStateException expected) {
                            // already released or expired
                        }
                    }
                }
                case 3 -> {
                    if (!open.isEmpty()) {
                        inventory.release(open.remove(random.nextInt(open.size())));
                    }
                }
                default -> clock.advance(Duration.ofSeconds(random.nextInt(10)));
            }
            try {
                inventory.assertInvariants();
            } catch (IllegalStateException broken) {
                throw new AssertionError(context, broken);
            }
        }
        AtomicInteger sanity = new AtomicInteger();
        for (String sku : skus) {
            sanity.addAndGet(inventory.stockLevel(sku).available());
        }
        assertTrue(sanity.get() >= 0);
    }

    private static <T> java.util.concurrent.Callable<T> namedAs(String name, java.util.concurrent.Callable<T> body) {
        return () -> {
            Thread.currentThread().setName(name);
            return body.call();
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError(new TimeoutException("latch not released"));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
