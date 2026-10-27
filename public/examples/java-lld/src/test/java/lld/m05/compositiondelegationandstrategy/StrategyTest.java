package lld.m05.compositiondelegationandstrategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;
import lld.m05.compositiondelegationandstrategy.demo.InheritedLot;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class StrategyTest {

    private static final List<Spot> SPOTS = List.of(
            new Spot(1, 1, Size.LARGE),
            new Spot(2, 5, Size.SMALL),
            new Spot(3, 3, Size.MEDIUM),
            new Spot(4, 2, Size.MEDIUM));

    private static final Instant START = Instant.parse("2025-03-01T09:00:00Z");

    private static final class SettableClock extends Clock {
        private Instant now = START;

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final ToIntFunction<Duration> HOURLY = d -> (int) ((d.toMinutes() + 59) / 60) * 200;
    private static final ToIntFunction<Duration> FLAT = d -> 500;

    private static ParkingLot lot(AllocationStrategy strategy, Clock clock, ToIntFunction<Duration> fee) {
        return new ParkingLot(SPOTS, strategy, clock, fee);
    }

    private static int spotFor(AllocationStrategy strategy, Vehicle vehicle) {
        return lot(strategy, new SettableClock(), FLAT).park(vehicle).orElseThrow().spotId();
    }

    @Test
    void nearestEntranceTakesTheClosestFittingSpotEvenIfItWastesALargeOne() {
        assertEquals(1, spotFor(new NearestEntrance(), new Vehicle("S-1", Size.SMALL)));
        assertEquals(1, spotFor(new NearestEntrance(), new Vehicle("M-1", Size.MEDIUM)));
    }

    @Test
    void bestFitKeepsLargeSpotsForLargeVehicles() {
        assertEquals(2, spotFor(new BestFit(), new Vehicle("S-1", Size.SMALL)));
        assertEquals(4, spotFor(new BestFit(), new Vehicle("M-1", Size.MEDIUM)));
        assertEquals(1, spotFor(new BestFit(), new Vehicle("L-1", Size.LARGE)));
    }

    @Test
    void seededRandomIsReproducible() {
        Vehicle car = new Vehicle("S-1", Size.SMALL);
        RandomSpot first = new RandomSpot(new Random(42));
        RandomSpot second = new RandomSpot(new Random(42));

        List<Integer> a = new ArrayList<>();
        List<Integer> b = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            a.add(first.choose(SPOTS, car).orElseThrow().id());
            b.add(second.choose(SPOTS, car).orElseThrow().id());
        }
        assertEquals(a, b);
        assertTrue(new HashSet<>(a).size() > 1, "eight draws from four spots should not all agree: " + a);
    }

    @Test
    void lotOffersOnlyFreeFittingSpotsAndNeverAnEmptyList() {
        AtomicInteger calls = new AtomicInteger();
        List<Integer> offered = new ArrayList<>();
        AllocationStrategy spy = (candidates, vehicle) -> {
            calls.incrementAndGet();
            candidates.forEach(s -> offered.add(s.id()));
            return Optional.of(candidates.get(0));
        };
        ParkingLot lot = lot(spy, new SettableClock(), FLAT);

        assertTrue(lot.park(new Vehicle("L-1", Size.LARGE)).isPresent());
        assertEquals(List.of(1), offered, "only the large spot fits a large vehicle");
        assertTrue(lot.park(new Vehicle("L-2", Size.LARGE)).isEmpty());
        assertEquals(1, calls.get(), "strategy is not called when nothing fits");
    }

    @Test
    void lotRejectsAStrategyThatBreaksItsContract() {
        Vehicle car = new Vehicle("S-1", Size.SMALL);

        assertThrows(IllegalStateException.class,
                () -> lot((c, v) -> Optional.of(new Spot(99, 0, Size.LARGE)), new SettableClock(), FLAT).park(car));
        assertThrows(IllegalStateException.class,
                () -> lot((c, v) -> Optional.empty(), new SettableClock(), FLAT).park(car));
    }

    @ParameterizedTest(name = "{index}: fee for 90 minutes = {2}")
    @MethodSource("strategyAndFeeCombinations")
    void anyStrategyComposesWithAnyFeeRuleWithoutANewClass(AllocationStrategy strategy, ToIntFunction<Duration> fee,
                                                           int expected) {
        SettableClock clock = new SettableClock();
        ParkingLot lot = lot(strategy, clock, fee);
        Ticket ticket = lot.park(new Vehicle("M-1", Size.MEDIUM)).orElseThrow();

        clock.advance(Duration.ofMinutes(90));

        assertEquals(expected, lot.leave(ticket));
        assertEquals(SPOTS.size(), lot.freeSpots());
    }

    static Stream<Arguments> strategyAndFeeCombinations() {
        List<AllocationStrategy> strategies =
                List.of(new NearestEntrance(), new BestFit(), new RandomSpot(new Random(7)));
        List<Arguments> all = new ArrayList<>();
        for (AllocationStrategy strategy : strategies) {
            all.add(Arguments.of(strategy, HOURLY, 400));
            all.add(Arguments.of(strategy, FLAT, 500));
        }
        return all.stream();
    }

    @Test
    void ticketCanBeUsedOnlyOnce() {
        ParkingLot lot = lot(new NearestEntrance(), new SettableClock(), FLAT);
        Ticket ticket = lot.park(new Vehicle("S-1", Size.SMALL)).orElseThrow();

        lot.leave(ticket);

        assertThrows(IllegalStateException.class, () -> lot.leave(ticket));
    }

    @Test
    void inheritedAndComposedVersionsChooseTheSameSpots() {
        Vehicle small = new Vehicle("S-1", Size.SMALL);

        assertEquals(spotFor(new NearestEntrance(), small), new InheritedLot.Nearest(SPOTS).allocate(small).orElseThrow().id());
        assertEquals(spotFor(new BestFit(), small), new InheritedLot.SmallestFirst(SPOTS).allocate(small).orElseThrow().id());
    }

    @RepeatedTest(50)
    void concurrentParkingNeverDoubleBooksASpot() throws Exception {
        int cars = 16;
        List<Spot> many = new ArrayList<>();
        for (int i = 0; i < cars; i++) {
            many.add(new Spot(i, i, Size.MEDIUM));
        }
        ParkingLot lot = new ParkingLot(many, new NearestEntrance(), new SettableClock(), FLAT);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Ticket>> futures = new ArrayList<>();
            for (int i = 0; i < cars; i++) {
                Vehicle car = new Vehicle("P-" + i, Size.MEDIUM);
                futures.add(pool.submit(() -> {
                    start.await();
                    return lot.park(car).orElseThrow();
                }));
            }
            start.countDown();
            Set<Integer> spotIds = new HashSet<>();
            for (Future<Ticket> future : futures) {
                spotIds.add(future.get(10, TimeUnit.SECONDS).spotId());
            }
            assertEquals(cars, spotIds.size());
            assertEquals(0, lot.freeSpots());
        } finally {
            pool.shutdownNow();
        }
    }
}
