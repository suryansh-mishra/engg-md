package lld.m06.publicapisurfaceandminimalinterfaces;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SeatDeskContractTest {

    private SeatDesk desk() {
        return SeatDesks.inMemory(Set.of("A1", "A2", "B1"));
    }

    @Test
    void publicSurfaceStaysAtFourMethodsAndHidesTheImplementation() {
        long publicMethods = Arrays.stream(SeatDesk.class.getMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()))
                .count();
        assertEquals(4, publicMethods, "adding a fifth method is an API decision, not an accident");
        assertFalse(Modifier.isPublic(desk().getClass().getModifiers()),
                "callers must not be able to name the implementation");
    }

    @Test
    void holdThenConfirmWalksTheLegalPath() {
        SeatDesk desk = desk();
        Hold held = desk.hold("A1", "ada");
        assertEquals(HoldState.HELD, held.state());
        Hold confirmed = desk.confirm(held.holdId());
        assertEquals(HoldState.CONFIRMED, confirmed.state());
        assertEquals(HoldState.HELD, held.state(), "earlier snapshot is immutable");
        assertEquals(confirmed, desk.find(held.holdId()).orElseThrow());
    }

    @Test
    void takenSeatIsRejectedAndChangesNothing() {
        SeatDesk desk = desk();
        Hold first = desk.hold("A1", "ada");
        SeatTakenException e = assertThrows(SeatTakenException.class, () -> desk.hold("A1", "grace"));
        assertEquals("A1", e.seatId());
        assertEquals(first, desk.find(first.holdId()).orElseThrow());
    }

    @Test
    void releaseFreesTheSeatAndIsIdempotent() {
        SeatDesk desk = desk();
        Hold first = desk.hold("A2", "ada");
        desk.release(first.holdId());
        desk.release(first.holdId());
        Hold second = desk.hold("A2", "grace");
        assertEquals("grace", second.customerId());
        assertEquals(HoldState.RELEASED, desk.find(first.holdId()).orElseThrow().state());
    }

    @Test
    void illegalStatesAndArgumentsUseDifferentExceptions() {
        SeatDesk desk = desk();
        Hold held = desk.hold("B1", "ada");
        desk.confirm(held.holdId());
        assertThrows(IllegalStateException.class, () -> desk.confirm(held.holdId()));
        assertThrows(IllegalStateException.class, () -> desk.release(held.holdId()));
        assertThrows(IllegalArgumentException.class, () -> desk.hold("Z9", "ada"));
        assertThrows(IllegalArgumentException.class, () -> desk.confirm("h-404"));
        assertThrows(IllegalArgumentException.class, () -> desk.hold(" ", "ada"));
        assertThrows(NullPointerException.class, () -> desk.hold(null, "ada"));
        assertTrue(desk.find("h-404").isEmpty(), "absence is an Optional, not an exception");
    }

    @Test
    void exactlyOneOfManyConcurrentCallersWinsTheSameSeat() throws Exception {
        SeatDesk desk = desk();
        int callers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger winners = new AtomicInteger();
            AtomicInteger losers = new AtomicInteger();
            Future<?>[] futures = new Future<?>[callers];
            for (int i = 0; i < callers; i++) {
                String customer = "c" + i;
                futures[i] = pool.submit(() -> {
                    start.await();
                    try {
                        desk.hold("A1", customer);
                        winners.incrementAndGet();
                    } catch (SeatTakenException expected) {
                        losers.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            assertEquals(1, winners.get());
            assertEquals(callers - 1, losers.get());
        } finally {
            pool.shutdownNow();
        }
    }
}
