package lld.m14.tradeoffpromptsandfailurereview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.m14.rubricandscoring.Dimension;
import lld.m14.tradeoffpromptsandfailurereview.flawed.FlawedSeatHolds;
import lld.m14.tradeoffpromptsandfailurereview.flawed.ReviewedSeatHolds;
import lld.m14.tradeoffpromptsandfailurereview.flawed.ReviewedSeatHolds.ConfirmResult;
import lld.m14.tradeoffpromptsandfailurereview.flawed.ReviewedSeatHolds.State;
import org.junit.jupiter.api.Test;

class TradeoffPromptsAndFailureReviewTest {

    // ---------- answer shape and failure log ----------

    @Test
    void aTradeoffAnswerNeedsAllFourPartsAndARealReversalCondition() {
        TradeoffAnswer full = new TradeoffAnswer(
                "One lock per lot",
                "Fewer than 500 spots and a single process",
                "Unrelated levels contend on the same lock",
                "Profiling shows lock wait above 5% of request time");
        TradeoffAnswer noReversal = new TradeoffAnswer("Per-level locks", "Throughput", "More code", " ");
        TradeoffAnswer echo = new TradeoffAnswer("Per-level locks", "Throughput", "More code", "throughput ");

        assertTrue(full.isComplete());
        assertEquals(List.of("reversalCondition"), noReversal.missingParts());
        assertEquals(1, echo.missingParts().size());
        assertTrue(echo.missingParts().getFirst().startsWith("reversalCondition (repeats"));
    }

    @Test
    void theLogReportsOnlyModesThatRecurAndPointsAtTheWeakestDimension() {
        FailureLog log = new FailureLog()
                .record("mock-1", FailureMode.CHECK_THEN_ACT, FailureMode.NO_NON_GOALS, FailureMode.MONEY_AS_DOUBLE)
                .record("mock-2", FailureMode.CHECK_THEN_ACT, FailureMode.GUARD_NOT_NAMED)
                .record("mock-3", FailureMode.CHECK_THEN_ACT, FailureMode.GUARD_NOT_NAMED, FailureMode.NO_NON_GOALS);

        assertEquals(3, log.mocks());
        assertEquals(List.of(FailureMode.CHECK_THEN_ACT, FailureMode.NO_NON_GOALS, FailureMode.GUARD_NOT_NAMED),
                log.recurring(2));
        assertEquals(List.of(FailureMode.CHECK_THEN_ACT), log.recurring(3));
        assertEquals(Dimension.CONCURRENCY, log.practiseNext(2));
    }

    // ---------- the seven seeded defects, shown one by one ----------

    @Test
    void defect1_swallowedPaymentFailureStillSellsTheSeat() throws Exception {
        FlawedSeatHolds service = new FlawedSeatHolds((user, amount) -> {
            throw new IllegalStateException("gateway down");
        });
        service.addSeat("A1", 25.0);
        service.hold("A1", "ann", 60_000);

        assertTrue(service.confirm("A1", "ann")); // reports success
        assertTrue(service.isSold("A1")); // sold without payment
    }

    @Test
    void defect2_checkThenActLetsTwoCallersBothHoldTheSameSeat() throws Exception {
        GatedMap gated = new GatedMap();
        FlawedSeatHolds service = new FlawedSeatHolds((u, a) -> {}, gated);
        service.addSeat("A1", 25.0);

        List<Boolean> results = runBoth(
                () -> service.hold("A1", "ann", 60_000),
                () -> service.hold("A1", "bob", 60_000));

        assertEquals(List.of(true, true), results); // both believe they hold seat A1
    }

    @Test
    void defect3_booleanFlagsLetASoldSeatBeHeldAgainAfterTheSweep() {
        FlawedSeatHolds service = new FlawedSeatHolds((u, a) -> {});
        service.addSeat("A1", 25.0);
        service.hold("A1", "ann", -1); // already expired; the real clock offers no other way to test it
        assertTrue(service.confirm("A1", "ann"));
        service.sweepExpired(); // frees "held" but nothing consults "sold"

        assertTrue(service.hold("A1", "bob", 60_000));
        assertTrue(service.isSold("A1")); // sold to ann and now held by bob
    }

    @Test
    void defect4_doubleMoneyDoesNotSumTenDimesToOne() {
        FlawedSeatHolds service = new FlawedSeatHolds((u, a) -> {});
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ids.add("S" + i);
            service.addSeat("S" + i, 0.10);
        }

        assertNotEquals(1.0, service.totalPrice(ids));
        assertEquals(0.9999999999999999, service.totalPrice(ids));
    }

    @Test
    void defect5_wallClockMeansExpiryCannotBeControlledByATest() {
        FlawedSeatHolds service = new FlawedSeatHolds((u, a) -> {});
        service.addSeat("A1", 25.0);
        service.hold("A1", "ann", 60_000);
        service.sweepExpired();

        // A one-minute hold cannot be expired by a test that cannot move time; it would have to
        // sleep for a minute. The only lever is a negative TTL, which is not a real input.
        assertFalse(service.hold("A1", "bob", 60_000));

        service.addSeat("A2", 25.0);
        service.hold("A2", "ann", -1);
        service.sweepExpired();
        assertTrue(service.hold("A2", "bob", 60_000));
    }

    @Test
    void defect6_theGetterHandsOutTheInternalAuditList() {
        FlawedSeatHolds service = new FlawedSeatHolds((u, a) -> {});
        service.addSeat("A1", 25.0);
        service.hold("A1", "ann", 60_000);

        service.auditLog().clear(); // a caller erases the service's own history

        assertTrue(service.auditLog().isEmpty());
    }

    @Test
    void defect7_equalHoldsHaveDifferentHashCodesSoHashSetsLoseThem() {
        FlawedSeatHolds.Hold first = new FlawedSeatHolds.Hold("A1", "ann", 1_000L);
        FlawedSeatHolds.Hold second = new FlawedSeatHolds.Hold("A1", "ann", 2_000L);
        Set<FlawedSeatHolds.Hold> set = new HashSet<>();
        set.add(first);

        assertEquals(first, second);
        assertNotEquals(first.hashCode(), second.hashCode());
        assertFalse(set.contains(second));
    }

    // ---------- the corrected design ----------

    @Test
    void fixed_paymentFailureIsAResultAndTheSeatStaysHeld() {
        MutableClock clock = new MutableClock();
        ReviewedSeatHolds service = new ReviewedSeatHolds((user, cents) -> {
            throw new ReviewedSeatHolds.PaymentException("declined");
        }, clock);
        service.addSeat("A1", 2_500);
        service.hold("A1", "ann", Duration.ofMinutes(5));

        assertEquals(new ConfirmResult.PaymentFailed("A1", "declined"), service.confirm("A1", "ann"));
        assertEquals(State.HELD, service.stateOf("A1"));
    }

    @Test
    void fixed_aSoldSeatNeverReturnsToFreeAndExpiryNeedsNoSleeping() {
        MutableClock clock = new MutableClock();
        ReviewedSeatHolds service = new ReviewedSeatHolds((u, c) -> {}, clock);
        service.addSeat("A1", 2_500);
        service.addSeat("A2", 2_500);

        assertTrue(service.hold("A1", "ann", Duration.ofMinutes(5)));
        assertTrue(service.hold("A2", "ann", Duration.ofMinutes(5)));
        assertEquals(new ConfirmResult.Confirmed("A1", 2_500), service.confirm("A1", "ann"));
        clock.advance(Duration.ofMinutes(6));
        service.sweepExpired();

        assertEquals(State.SOLD, service.stateOf("A1"));
        assertEquals(State.FREE, service.stateOf("A2")); // the unconfirmed hold expired
        assertFalse(service.hold("A1", "bob", Duration.ofMinutes(5)));
        assertTrue(service.hold("A2", "bob", Duration.ofMinutes(5)));
        assertEquals(new ConfirmResult.NoValidHold("A2"), service.confirm("A2", "ann"));
    }

    @Test
    void fixed_moneyIsWholeCentsAndTheAuditCopyIsReadOnly() {
        ReviewedSeatHolds service = new ReviewedSeatHolds((u, c) -> {}, new MutableClock());
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ids.add("S" + i);
            service.addSeat("S" + i, 10);
        }
        service.hold("S0", "ann", Duration.ofMinutes(1));

        assertEquals(100, service.totalCents(ids));
        assertThrows(UnsupportedOperationException.class, () -> service.auditLog().clear());
        assertEquals(1, service.auditLog().size());
    }

    @Test
    void fixed_twoCallersRacingForOneSeatAlwaysProduceExactlyOneWinner() throws Exception {
        for (int round = 0; round < 200; round++) {
            ReviewedSeatHolds service = new ReviewedSeatHolds((u, c) -> {}, new MutableClock());
            service.addSeat("A1", 2_500);
            CyclicBarrier start = new CyclicBarrier(2);

            List<Boolean> results = runBoth(
                    () -> { start.await(2, TimeUnit.SECONDS); return service.hold("A1", "ann", Duration.ofMinutes(1)); },
                    () -> { start.await(2, TimeUnit.SECONDS); return service.hold("A1", "bob", Duration.ofMinutes(1)); });

            assertEquals(1, results.stream().filter(Boolean::booleanValue).count(), "round " + round);
        }
    }

    // ---------- helpers ----------

    private static List<Boolean> runBoth(Callable<Boolean> a, Callable<Boolean> b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> fa = pool.submit(a);
            Future<Boolean> fb = pool.submit(b);
            return List.of(fa.get(5, TimeUnit.SECONDS), fb.get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    /** Pauses both callers between the existence check and the insert, forcing the bad interleaving. */
    private static final class GatedMap extends ConcurrentHashMap<String, FlawedSeatHolds.Hold> {
        private final CyclicBarrier barrier = new CyclicBarrier(2);

        @Override
        public boolean containsKey(Object key) {
            boolean present = super.containsKey(key);
            try {
                barrier.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return present;
        }
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now = Instant.parse("2024-01-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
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
}
