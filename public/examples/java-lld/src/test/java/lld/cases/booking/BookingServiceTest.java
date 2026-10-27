package lld.cases.booking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BookingServiceTest {
    private static final Instant T0 = Instant.parse("2030-06-01T09:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(10);

    private MutableClock clock;
    private BookingService bookings;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(T0);
        bookings = new BookingService(clock);
    }

    private static Interval minutes(int from, int to) {
        return new Interval(T0.plus(Duration.ofMinutes(from)), T0.plus(Duration.ofMinutes(to)));
    }

    @ParameterizedTest(name = "[{0},{1}) against existing [10,20) overlaps={2}")
    @CsvSource({
        "0,10,false", "20,30,false", "0,11,true", "19,30,true", "10,20,true", "12,15,true", "5,25,true",
        "0,5,false", "25,30,false", "9,10,false", "9,11,true", "19,20,true"
    })
    void halfOpenBoundaries(int from, int to, boolean overlaps) {
        Interval existing = minutes(10, 20);
        Interval candidate = minutes(from, to);

        assertEquals(overlaps, existing.overlaps(candidate));
        assertEquals(overlaps, candidate.overlaps(existing), "overlap is symmetric");
        bookings.hold("room", existing, "alice", TTL);
        if (overlaps) {
            assertThrows(SlotUnavailableException.class, () -> bookings.hold("room", candidate, "bob", TTL));
        } else {
            bookings.hold("room", candidate, "bob", TTL);
            assertEquals(2, bookings.blocked("room").size());
        }
    }

    @Test
    void intervalContainsStartButNotEndAndRejectsEmptyOrReversed() {
        Interval interval = minutes(0, 10);

        assertTrue(interval.contains(interval.start()));
        assertFalse(interval.contains(interval.end()));
        assertThrows(IllegalArgumentException.class, () -> minutes(5, 5));
        assertThrows(IllegalArgumentException.class, () -> minutes(6, 5));
        assertEquals(Duration.ofMinutes(10), interval.length());
    }

    @Test
    void holdBlocksCompetitorsAndConfirmKeepsTheSlotTaken() {
        Hold hold = bookings.hold("room", minutes(10, 20), "alice", TTL);

        SlotUnavailableException refused =
                assertThrows(SlotUnavailableException.class, () -> bookings.hold("room", minutes(15, 25), "bob", TTL));
        assertEquals(minutes(10, 20), refused.conflict());

        Booking booking = bookings.confirm(hold.id());
        assertEquals("alice", booking.owner());
        assertFalse(bookings.isFree("room", minutes(19, 21)));
        assertEquals(Optional.of(BookingStatus.CONFIRMED), bookings.status(hold.id()));
    }

    @Test
    void sameIntervalOnAnotherResourceIsIndependent() {
        bookings.hold("room-1", minutes(10, 20), "alice", TTL);
        bookings.hold("room-2", minutes(10, 20), "bob", TTL);

        assertEquals(1, bookings.blocked("room-1").size());
        assertEquals(1, bookings.blocked("room-2").size());
    }

    @Test
    void holdExpiresExactlyAtDeadline() {
        Hold hold = bookings.hold("room", minutes(10, 20), "alice", TTL);

        clock.advance(TTL.minusNanos(1));
        assertFalse(bookings.isFree("room", minutes(10, 20)), "one nanosecond before the deadline the hold still blocks");

        clock.advance(Duration.ofNanos(1));
        assertTrue(bookings.isFree("room", minutes(10, 20)), "at the deadline the hold no longer blocks");
        assertEquals(Optional.of(BookingStatus.EXPIRED), bookings.status(hold.id()));
        assertThrows(HoldExpiredException.class, () -> bookings.confirm(hold.id()));
    }

    @Test
    void confirmOneNanoBeforeDeadlineSucceeds() {
        Hold hold = bookings.hold("room", minutes(10, 20), "alice", TTL);

        clock.advance(TTL.minusNanos(1));

        assertEquals(hold.id(), bookings.confirm(hold.id()).id());
    }

    @Test
    void expiredHoldIsPurgedWhenACompetitorArrives() {
        Hold stale = bookings.hold("room", minutes(10, 20), "alice", TTL);
        clock.advance(TTL);

        Hold fresh = bookings.hold("room", minutes(12, 18), "bob", TTL);

        assertEquals(List.of(minutes(12, 18)), bookings.blocked("room"));
        assertEquals(Optional.of(BookingStatus.EXPIRED), bookings.status(stale.id()));
        assertEquals(Optional.of(BookingStatus.HELD), bookings.status(fresh.id()));
    }

    @Test
    void releaseCancelAndTransitionsFollowTheStateMachine() {
        Hold hold = bookings.hold("room", minutes(0, 10), "alice", TTL);
        assertTrue(bookings.releaseHold(hold.id()));
        assertFalse(bookings.releaseHold(hold.id()));
        assertThrows(BookingStateException.class, () -> bookings.confirm(hold.id()));
        assertThrows(BookingStateException.class, () -> bookings.cancel(hold.id()));
        assertTrue(bookings.isFree("room", minutes(0, 10)));

        Hold second = bookings.hold("room", minutes(0, 10), "bob", TTL);
        bookings.confirm(second.id());
        assertThrows(BookingStateException.class, () -> bookings.confirm(second.id()));
        assertThrows(BookingStateException.class, () -> bookings.releaseHold(second.id()));
        assertTrue(bookings.cancel(second.id()));
        assertFalse(bookings.cancel(second.id()));
        assertTrue(bookings.isFree("room", minutes(0, 10)));
        assertThrows(UnknownBookingException.class, () -> bookings.confirm(new BookingId(404)));
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> bookings.hold(" ", minutes(0, 1), "a", TTL));
        assertThrows(IllegalArgumentException.class, () -> bookings.hold("r", minutes(0, 1), "", TTL));
        assertThrows(IllegalArgumentException.class, () -> bookings.hold("r", minutes(0, 1), "a", Duration.ZERO));
        assertThrows(NullPointerException.class, () -> bookings.hold("r", null, "a", TTL));
    }

    @Test
    void sweepAndForgetOnlyTouchWhatIsDue() {
        bookings.hold("a", minutes(0, 5), "x", Duration.ofMinutes(1));
        bookings.hold("b", minutes(0, 5), "y", Duration.ofMinutes(30));
        clock.advance(Duration.ofMinutes(1));

        assertEquals(1, bookings.expireDue());
        assertEquals(0, bookings.expireDue());
        assertEquals(1, bookings.forgetTerminal());
        assertEquals(1, bookings.blocked("b").size());
    }

    private record ModelEntry(Interval interval, BookingStatus status, Instant deadline) {
        boolean live(Instant now) {
            return status == BookingStatus.CONFIRMED || (status == BookingStatus.HELD && now.isBefore(deadline));
        }
    }

    @Test
    void seededRandomOperationsMatchABruteForceModel() {
        long seed = 77L;
        SplittableRandom random = new SplittableRandom(seed);
        Map<BookingId, ModelEntry> model = new HashMap<>();
        List<BookingId> known = new ArrayList<>();
        for (int step = 0; step < 3000; step++) {
            String context = "seed=" + seed + " step=" + step;
            Instant now = clock.instant();
            switch (random.nextInt(5)) {
                case 0, 1 -> {
                    int from = random.nextInt(50);
                    Interval wanted = minutes(from, from + 1 + random.nextInt(10));
                    boolean expectFree = model.values().stream()
                            .noneMatch(entry -> entry.live(now) && entry.interval().overlaps(wanted));
                    Duration ttl = Duration.ofMinutes(1 + random.nextInt(10));
                    if (expectFree) {
                        Hold hold = bookings.hold("r", wanted, "o", ttl);
                        model.put(hold.id(), new ModelEntry(wanted, BookingStatus.HELD, now.plus(ttl)));
                        known.add(hold.id());
                    } else {
                        assertThrows(SlotUnavailableException.class, () -> bookings.hold("r", wanted, "o", ttl), context);
                    }
                }
                case 2 -> pickAndApply(random, known, model, now, context, Op.CONFIRM);
                case 3 -> pickAndApply(random, known, model, now, context, random.nextBoolean() ? Op.CANCEL : Op.RELEASE);
                default -> clock.advance(Duration.ofMinutes(random.nextInt(4)));
            }
            List<Interval> expected = model.values().stream()
                    .filter(entry -> entry.live(clock.instant()))
                    .map(ModelEntry::interval)
                    .sorted(Comparator.comparing(Interval::start))
                    .toList();
            assertEquals(expected, bookings.blocked("r"), context);
            for (int i = 1; i < expected.size(); i++) {
                assertFalse(expected.get(i - 1).overlaps(expected.get(i)), context);
            }
            model.replaceAll((id, entry) -> entry.status() == BookingStatus.HELD && !entry.live(clock.instant())
                    ? new ModelEntry(entry.interval(), BookingStatus.EXPIRED, entry.deadline())
                    : entry);
        }
    }

    private enum Op { CONFIRM, CANCEL, RELEASE }

    private void pickAndApply(SplittableRandom random, List<BookingId> known, Map<BookingId, ModelEntry> model,
            Instant now, String context, Op op) {
        if (known.isEmpty()) {
            return;
        }
        BookingId id = known.get(random.nextInt(known.size()));
        ModelEntry entry = model.get(id);
        BookingStatus status = entry.status();
        boolean heldAndLate = status == BookingStatus.HELD && !now.isBefore(entry.deadline());
        if (heldAndLate) {
            status = BookingStatus.EXPIRED;
        }
        switch (op) {
            case CONFIRM -> {
                if (status == BookingStatus.HELD) {
                    bookings.confirm(id);
                    model.put(id, new ModelEntry(entry.interval(), BookingStatus.CONFIRMED, entry.deadline()));
                } else if (status == BookingStatus.EXPIRED) {
                    assertThrows(HoldExpiredException.class, () -> bookings.confirm(id), context);
                } else {
                    assertThrows(BookingStateException.class, () -> bookings.confirm(id), context);
                }
            }
            case CANCEL -> {
                if (status == BookingStatus.CONFIRMED) {
                    assertTrue(bookings.cancel(id), context);
                    model.put(id, new ModelEntry(entry.interval(), BookingStatus.CANCELLED, entry.deadline()));
                } else if (status == BookingStatus.CANCELLED) {
                    assertFalse(bookings.cancel(id), context);
                } else {
                    assertThrows(BookingStateException.class, () -> bookings.cancel(id), context);
                }
            }
            case RELEASE -> {
                if (status == BookingStatus.HELD) {
                    assertTrue(bookings.releaseHold(id), context);
                    model.put(id, new ModelEntry(entry.interval(), BookingStatus.RELEASED, entry.deadline()));
                } else if (status == BookingStatus.RELEASED || status == BookingStatus.EXPIRED) {
                    assertFalse(bookings.releaseHold(id), context);
                } else {
                    assertThrows(BookingStateException.class, () -> bookings.releaseHold(id), context);
                }
            }
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void exactlyOneOfManyCompetingHoldsWins() throws Exception {
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String owner = "user-" + i;
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        bookings.hold("room", minutes(10, 20), owner, TTL);
                        return true;
                    } catch (SlotUnavailableException lost) {
                        return false;
                    }
                }));
            }
            int winners = 0;
            for (Future<Boolean> result : results) {
                if (result.get(10, TimeUnit.SECONDS)) {
                    winners++;
                }
            }
            assertEquals(1, winners);
            assertEquals(1, bookings.blocked("room").size());
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void concurrentRandomHoldsNeverProduceOverlappingLiveEntries() throws Exception {
        int threads = 6;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                SplittableRandom random = new SplittableRandom(1000 + t);
                work.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 40; i++) {
                        int from = random.nextInt(60);
                        try {
                            bookings.hold("room", minutes(from, from + 1 + random.nextInt(8)), "u", TTL);
                        } catch (SlotUnavailableException expected) {
                            // losing a contended slot is a normal outcome
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> unit : work) {
                unit.get(20, TimeUnit.SECONDS);
            }
            List<Interval> live = bookings.blocked("room");
            for (int i = 1; i < live.size(); i++) {
                assertFalse(live.get(i - 1).overlaps(live.get(i)), live.get(i - 1) + " vs " + live.get(i));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void competitorWaitsOutsideTheCriticalSectionAndThenLoses() throws Exception {
        CountDownLatch firstInsideLock = new CountDownLatch(1);
        CountDownLatch letFirstFinish = new CountDownLatch(1);
        Thread[] second = new Thread[1];
        Clock scripted = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return clock.getZone();
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                if (Thread.currentThread().getName().equals("first-holder")) {
                    firstInsideLock.countDown();
                    awaitLatch(letFirstFinish);
                }
                return clock.instant();
            }
        };
        BookingService scriptedBookings = new BookingService(scripted);
        ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
            Thread t = new Thread(runnable);
            t.setDaemon(true);
            return t;
        });
        try {
            Future<Hold> first = pool.submit(() -> {
                Thread.currentThread().setName("first-holder");
                return scriptedBookings.hold("room", minutes(10, 20), "alice", TTL);
            });
            awaitLatch(firstInsideLock);
            Future<Boolean> rival = pool.submit(() -> {
                second[0] = Thread.currentThread();
                try {
                    scriptedBookings.hold("room", minutes(15, 25), "bob", TTL);
                    return true;
                } catch (SlotUnavailableException lost) {
                    return false;
                }
            });
            long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((second[0] == null || second[0].getState() != Thread.State.WAITING) && System.nanoTime() < giveUp) {
                Thread.onSpinWait();
            }
            assertEquals(Thread.State.WAITING, second[0].getState(), "rival must be parked on the resource lock");
            letFirstFinish.countDown();

            assertEquals(BookingStatus.HELD, scriptedBookings.status(first.get(5, TimeUnit.SECONDS).id()).orElseThrow());
            assertFalse(rival.get(5, TimeUnit.SECONDS), "the rival saw the first hold and lost");
            assertEquals(List.of(minutes(10, 20)), scriptedBookings.blocked("room"));
        } finally {
            letFirstFinish.countDown();
            pool.shutdownNow();
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("latch not released in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
