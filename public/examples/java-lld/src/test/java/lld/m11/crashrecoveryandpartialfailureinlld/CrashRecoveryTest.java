package lld.m11.crashrecoveryandpartialfailureinlld;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lld.m11.crashrecoveryandpartialfailureinlld.demo.NaiveFlow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CrashRecoveryTest {

    /** Each constant is one place the process (or the network) can fail during {@link PaymentFlow#pay}. */
    enum CrashPoint {
        BEFORE_INTENT("before-intent", 0),
        AFTER_INTENT("after-intent", 0),
        PROVIDER_ACCEPTS_THEN_TIMES_OUT(null, 1),
        AFTER_PROVIDER_BEFORE_RECORD("after-provider-before-record", 0),
        AFTER_RECORD_BEFORE_PUBLISH("after-record-before-publish", 0),
        AFTER_PUBLISH_BEFORE_MARK("after-publish-before-mark", 0);

        final String point;
        final int providerFailures;

        CrashPoint(String point, int providerFailures) {
            this.point = point;
            this.providerFailures = providerFailures;
        }

        Crash crash() {
            return p -> {
                if (p.equals(point)) {
                    throw new SimulatedCrash(p);
                }
            };
        }
    }

    private static Crash crashAt(String target) {
        return p -> {
            if (p.equals(target)) {
                throw new SimulatedCrash(p);
            }
        };
    }

    @Test
    void happyPathChargesOnceCapturesAndPublishesOnce() {
        PaymentDb db = new PaymentDb();
        FakeChargeProvider provider = new FakeChargeProvider(0, 0);
        EventBus bus = new EventBus();
        new PaymentFlow(db, provider, bus).pay("p1", 100, Crash.NEVER);
        assertEquals(PaymentDb.State.CAPTURED, db.find("p1").orElseThrow().state());
        assertEquals(1, provider.chargeCount());
        assertEquals(List.of("evt-p1"), bus.published());
        assertTrue(db.unpublished().isEmpty());
    }

    @ParameterizedTest
    @EnumSource(CrashPoint.class)
    void everyCrashPointRecoversToExactlyOneChargeOneCapturedPaymentAndAtLeastOneEvent(CrashPoint where) {
        PaymentDb db = new PaymentDb();
        FakeChargeProvider provider = new FakeChargeProvider(where.providerFailures, 0);
        EventBus bus = new EventBus();

        assertThrows(RuntimeException.class, () -> new PaymentFlow(db, provider, bus).pay("p1", 100, where.crash()));

        // restart: new objects over the same durable state, then recovery, then the caller retries what it must
        new Recovery(db, provider, bus).runOnce(Crash.NEVER);
        new PaymentFlow(db, provider, bus).pay("p1", 100, Crash.NEVER);

        assertEquals(1, provider.chargeCount(), "exactly one real charge at " + where);
        assertEquals(PaymentDb.State.CAPTURED, db.find("p1").orElseThrow().state());
        Set<String> distinct = new HashSet<>(bus.published());
        assertEquals(Set.of("evt-p1"), distinct);
        assertTrue(bus.published().size() >= 1, "events are at-least-once; duplicates are allowed, losses are not");
        assertEquals(List.of("charge p1 +100"), db.ledger());
        assertTrue(db.unpublished().isEmpty());
    }

    @Test
    void anUnknownProviderOutcomeIsLeftPendingNotRecordedAsAFailure() {
        PaymentDb db = new PaymentDb();
        FakeChargeProvider provider = new FakeChargeProvider(1, 0);
        assertThrows(UnknownOutcomeException.class, () -> new PaymentFlow(db, provider, new EventBus()).pay("p1", 100, Crash.NEVER));
        assertEquals(PaymentDb.State.PENDING, db.find("p1").orElseThrow().state());
        assertEquals(1, provider.chargeCount(), "the provider did charge; a failure record would have been a lie");
    }

    @Test
    void recoveryChargesWithTheSameKeyOnlyWhenTheProviderHasNoRecord() {
        PaymentDb db = new PaymentDb();
        db.recordIntent("p1", 100); // crashed right after the intent: provider never called
        FakeChargeProvider provider = new FakeChargeProvider(0, 0);
        new Recovery(db, provider, new EventBus()).runOnce(Crash.NEVER);
        assertEquals(1, provider.chargeCount());
        assertEquals(1, provider.chargeCalls());

        PaymentDb db2 = new PaymentDb();
        db2.recordIntent("p2", 100);
        FakeChargeProvider provider2 = new FakeChargeProvider(0, 0);
        provider2.charge("p2", 100); // provider already did it; the response was lost
        new Recovery(db2, provider2, new EventBus()).runOnce(Crash.NEVER);
        assertEquals(1, provider2.chargeCount());
        assertEquals(1, provider2.chargeCalls(), "lookup found the effect, so recovery did not call charge again");
    }

    @Test
    void recoveryIsRepeatableAndSurvivesItsOwnCrash() {
        PaymentDb db = new PaymentDb();
        db.recordIntent("p1", 100);
        FakeChargeProvider provider = new FakeChargeProvider(0, 0);
        EventBus bus = new EventBus();
        assertThrows(SimulatedCrash.class, () -> new Recovery(db, provider, bus).runOnce(crashAt("recovery-after-provider-before-record")));
        new Recovery(db, provider, bus).runOnce(Crash.NEVER);
        new Recovery(db, provider, bus).runOnce(Crash.NEVER);
        assertEquals(1, provider.chargeCount());
        assertEquals(1, provider.chargeCalls());
        assertEquals(List.of("evt-p1"), bus.published());
    }

    @Test
    void aSamePaymentIdWithADifferentAmountIsRejectedRatherThanSilentlyReused() {
        PaymentDb db = new PaymentDb();
        db.recordIntent("p1", 100);
        assertEquals(100, db.recordIntent("p1", 100).amount());
        assertThrows(IllegalStateException.class, () -> db.recordIntent("p1", 101));
    }

    @Test
    void theNaiveFlowChargesTwiceBecauseNothingDurableSaysACrashedAttemptAlreadyCharged() {
        FakeChargeProvider provider = new FakeChargeProvider(0, 0);
        NaiveFlow naive = new NaiveFlow(provider);
        assertThrows(SimulatedCrash.class, () -> naive.pay("order-1", 100, crashAt("after-provider-before-record")));
        assertFalse(naive.recorded("order-1"));
        naive.pay("order-1", 100, Crash.NEVER);
        assertEquals(2, provider.chargeCount(), "customer charged twice");
    }

    @Test
    void compensationAppendsARefundLineAndKeepsTheChargeInHistory() {
        PaymentDb db = new PaymentDb();
        FakeChargeProvider provider = new FakeChargeProvider(0, 0);
        new PaymentFlow(db, provider, new EventBus()).pay("p1", 100, Crash.NEVER);
        Compensation compensation = new Compensation(db, provider);
        compensation.refund("p1");
        compensation.refund("p1");
        assertEquals(List.of("charge p1 +100", "refund p1 -100"), db.ledger(), "history is kept; the undo is a new line");
        assertEquals(1, provider.refundCount());
    }

    @Test
    void aRefundWithAnUnknownOutcomeIsRetriedWithTheSameKeyAndRefundsOnce() {
        PaymentDb db = new PaymentDb();
        FakeChargeProvider provider = new FakeChargeProvider(0, 1);
        new PaymentFlow(db, provider, new EventBus()).pay("p1", 100, Crash.NEVER);
        Compensation compensation = new Compensation(db, provider);
        assertThrows(UnknownOutcomeException.class, () -> compensation.refund("p1"));
        assertEquals(List.of("charge p1 +100"), db.ledger(), "no refund line until the provider call returned");
        compensation.refund("p1");
        assertEquals(1, provider.refundCount());
        assertEquals(List.of("charge p1 +100", "refund p1 -100"), db.ledger());
    }

    @Test
    void refundingAPendingOrUnknownPaymentIsRejected() {
        PaymentDb db = new PaymentDb();
        db.recordIntent("p1", 100);
        Compensation compensation = new Compensation(db, new FakeChargeProvider(0, 0));
        assertThrows(IllegalStateException.class, () -> compensation.refund("p1"));
        assertThrows(IllegalArgumentException.class, () -> compensation.refund("nope"));
    }
}
