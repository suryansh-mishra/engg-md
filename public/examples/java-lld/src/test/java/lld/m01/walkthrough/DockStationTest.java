package lld.m01.walkthrough;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.m01.walkthrough.DockStation.AlreadyDocked;
import lld.m01.walkthrough.DockStation.BikeId;
import lld.m01.walkthrough.DockStation.DockResult;
import lld.m01.walkthrough.DockStation.Docked;
import lld.m01.walkthrough.DockStation.StationFull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DockStationTest {

    private static BikeId bike(String id) {
        return new BikeId(id);
    }

    @Test
    void dockingIntoAnEmptyStationSucceeds() {
        DockStation station = new DockStation(2);

        DockResult result = station.dock(bike("a"));

        assertEquals(new Docked(1), result);
    }

    @Test
    void dockingBeyondCapacityReportsFullAndChangesNothing() {
        DockStation station = new DockStation(1);
        station.dock(bike("a"));

        assertInstanceOf(StationFull.class, station.dock(bike("b")));
        assertEquals(1, station.dockedCount());
    }

    @Test
    void dockingTheSameBikeTwiceIsRejected() {
        DockStation station = new DockStation(3);
        station.dock(bike("a"));

        assertInstanceOf(AlreadyDocked.class, station.dock(bike("a")));
        assertEquals(1, station.dockedCount());
    }

    @Test
    void checkOutReleasesTheLongestDockedBikeFirst() {
        DockStation station = new DockStation(3);
        station.dock(bike("a"));
        station.dock(bike("b"));

        assertEquals(Optional.of(bike("a")), station.checkOut());
        assertEquals(Optional.of(bike("b")), station.checkOut());
        assertEquals(Optional.empty(), station.checkOut());
    }

    @Test
    void aCheckedOutBikeCanBeDockedAgain() {
        DockStation station = new DockStation(1);
        station.dock(bike("a"));
        station.checkOut();

        assertEquals(new Docked(1), station.dock(bike("a")));
    }

    @Test
    void invalidInputsAreRejectedAtTheBoundary() {
        assertThrows(IllegalArgumentException.class, () -> new DockStation(0));
        assertThrows(IllegalArgumentException.class, () -> new BikeId(" "));
        assertThrows(NullPointerException.class, () -> new DockStation(1).dock(null));
    }

    @Test
    @Timeout(20)
    void concurrentDockingNeverExceedsCapacityAndEachBikeIsDockedOnce() throws Exception {
        int capacity = 5;
        int callers = 16;
        DockStation station = new DockStation(capacity);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<DockResult>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                BikeId id = bike("bike-" + i);
                results.add(pool.submit(() -> {
                    start.await();
                    return station.dock(id);
                }));
            }
            start.countDown();

            int docked = 0;
            for (Future<DockResult> result : results) {
                if (result.get(10, TimeUnit.SECONDS) instanceof Docked) {
                    docked++;
                }
            }

            assertEquals(capacity, docked);
            assertEquals(capacity, station.dockedCount());
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void scopeSheetEnforcesTheRequirementAndNonGoalBounds() {
        ScopeSheet valid = new ScopeSheet(
                List.of("dock a bike", "check out the oldest bike"),
                List.of("payments", "rider accounts", "bike maintenance"),
                List.of("single station"));
        assertEquals(2, valid.requirements().size());

        List<String> sevenRequirements = List.of("1", "2", "3", "4", "5", "6", "7");
        List<String> threeNonGoals = List.of("a", "b", "c");
        assertThrows(IllegalArgumentException.class,
                () -> new ScopeSheet(sevenRequirements, threeNonGoals, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ScopeSheet(List.of("one"), List.of("a", "b"), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ScopeSheet(List.of("one"), List.of("a", "b", " "), List.of()));
    }
}
