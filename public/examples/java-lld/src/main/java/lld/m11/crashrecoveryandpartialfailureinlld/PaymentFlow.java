package lld.m11.crashrecoveryandpartialfailureinlld;

import java.util.Objects;

/**
 * Charge flow designed so that every crash point leaves a state recovery can finish. The order of steps is the
 * design: record intent (with a stable key) BEFORE touching the provider, record the result AFTER, and publish
 * events from a stored queue instead of inline. An unknown provider outcome is not recorded as a failure.
 */
public final class PaymentFlow {

    private final PaymentDb db;
    private final ChargeProvider provider;
    private final EventBus bus;

    public PaymentFlow(PaymentDb db, ChargeProvider provider, EventBus bus) {
        this.db = Objects.requireNonNull(db, "db");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    public void pay(String paymentId, long amount, Crash crash) {
        crash.at("before-intent");
        db.recordIntent(paymentId, amount);
        crash.at("after-intent");
        provider.charge(paymentId, amount);
        crash.at("after-provider-before-record");
        db.markCaptured(paymentId);
        crash.at("after-record-before-publish");
        flushEvents(db, bus, crash);
    }

    static void flushEvents(PaymentDb db, EventBus bus, Crash crash) {
        for (PaymentDb.Event e : db.unpublished()) {
            bus.publish(e.id());
            crash.at("after-publish-before-mark");
            db.markPublished(e.id());
        }
    }
}
