package lld.cases.parking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import lld.cases.parking.ParkingLot.LotFullException;
import lld.cases.parking.TieredPricing.Rate;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ParkingLotConcurrencyTest {
    private final TestClock clock = new TestClock(Instant.parse("2026-10-25T08:00:00Z"));

    private PricingPolicy pricing() {
        EnumMap<VehicleSize, Rate> rates = new EnumMap<>(VehicleSize.class);
        for (VehicleSize size : VehicleSize.values()) {
            rates.put(size, new Rate(new Money(500), new Money(300), new Money(2000)));
        }
        return new TieredPricing(Duration.ofMinutes(15), rates);
    }

    private static <T> List<T> runAll(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CyclicBarrier start = new CyclicBarrier(threads);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                try {
                    results.add(future.get(20, TimeUnit.SECONDS));
                } catch (ExecutionException | TimeoutException e) {
                    throw new AssertionError("worker failed", e);
                }
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void manyCarsRacingForTheLastSpotYieldExactlyOneTicket() throws Exception {
        for (int round = 0; round < 50; round++) {
            ParkingLot lot = new ParkingLot(clock, new NearestSpotPolicy(), pricing(), List.of(new Spot(0, 0, VehicleSize.SMALL)));
            AtomicInteger plateCounter = new AtomicInteger();
            List<Boolean> admitted = runAll(8, () -> {
                try {
                    lot.enter("CAR-" + plateCounter.incrementAndGet(), VehicleSize.SMALL);
                    return true;
                } catch (LotFullException e) {
                    return false;
                }
            });
            assertEquals(1, admitted.stream().filter(Boolean::booleanValue).count(), "round " + round);
            assertEquals(1, lot.activeTicketCount());
        }
    }

    @RepeatedTest(50)
    void concurrentEntriesGetUniqueTicketIdsAndUniqueSpots() throws Exception {
        List<Spot> spots = new ArrayList<>();
        for (int level = 0; level < 4; level++) {
            for (int number = 0; number < 50; number++) {
                spots.add(new Spot(level, number, VehicleSize.MEDIUM));
            }
        }
        ParkingLot lot = new ParkingLot(clock, new BestFitPolicy(), pricing(), spots);
        AtomicInteger plateCounter = new AtomicInteger();
        List<List<Ticket>> perThread = runAll(8, () -> {
            List<Ticket> mine = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                mine.add(lot.enter("CAR-" + plateCounter.incrementAndGet(), VehicleSize.SMALL));
            }
            return mine;
        });
        Set<TicketId> ids = new HashSet<>();
        Set<Spot> usedSpots = new HashSet<>();
        for (List<Ticket> tickets : perThread) {
            for (Ticket ticket : tickets) {
                assertTrue(ids.add(ticket.id()), "duplicate ticket id " + ticket.id());
                assertTrue(usedSpots.add(ticket.spot()), "spot handed out twice " + ticket.spot());
            }
        }
        assertEquals(160, lot.activeTicketCount());
        assertEquals(40, lot.freeSpotCount(VehicleSize.SMALL));
    }

    @RepeatedTest(50)
    void enterAndExitChurnConservesSpots() throws Exception {
        List<Spot> spots = List.of(new Spot(0, 0, VehicleSize.SMALL), new Spot(0, 1, VehicleSize.SMALL), new Spot(0, 2, VehicleSize.SMALL));
        ParkingLot lot = new ParkingLot(clock, new NearestSpotPolicy(), pricing(), spots);
        AtomicInteger plateCounter = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        runAll(6, () -> {
            for (int i = 0; i < 300; i++) {
                try {
                    Ticket ticket = lot.enter("CAR-" + plateCounter.incrementAndGet(), VehicleSize.SMALL);
                    lot.exit(ticket.id());
                    completed.incrementAndGet();
                } catch (LotFullException expectedUnderContention) {
                    // the lot is deliberately smaller than the number of threads
                }
            }
            return null;
        });
        assertTrue(completed.get() > 0);
        assertEquals(0, lot.activeTicketCount());
        assertEquals(3, lot.freeSpotCount(VehicleSize.SMALL));
    }

    /** Deliberately unsafe reference: check and act are separate steps with a hook between them. */
    private static final class UncheckedSpotBook {
        private final Set<Spot> free = new HashSet<>();
        private final List<Spot> handedOut = new ArrayList<>();

        UncheckedSpotBook(Spot spot) {
            free.add(spot);
        }

        Optional<Spot> take(Runnable betweenCheckAndAct) {
            Optional<Spot> candidate;
            synchronized (this) {
                candidate = free.stream().findFirst();
            }
            betweenCheckAndAct.run();
            synchronized (this) {
                candidate.ifPresent(spot -> {
                    free.remove(spot);
                    handedOut.add(spot);
                });
            }
            return candidate;
        }

        synchronized int handedOutCount() {
            return handedOut.size();
        }
    }

    @RepeatedTest(50)
    void forcedInterleavingShowsWhyCheckAndActMustShareOneCriticalSection() throws Exception {
        UncheckedSpotBook book = new UncheckedSpotBook(new Spot(0, 0, VehicleSize.SMALL));
        CountDownLatch bothChecked = new CountDownLatch(2);
        Runnable rendezvous = () -> {
            bothChecked.countDown();
            try {
                if (!bothChecked.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("second thread never reached the check");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        };
        List<Optional<Spot>> results = runAll(2, () -> book.take(rendezvous));
        assertTrue(results.stream().allMatch(Optional::isPresent), "both callers saw the same spot as free");
        assertEquals(2, book.handedOutCount(), "one physical spot was handed out twice");
    }
}
