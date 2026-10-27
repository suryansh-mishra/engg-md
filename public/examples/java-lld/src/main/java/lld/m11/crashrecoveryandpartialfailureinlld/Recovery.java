package lld.m11.crashrecoveryandpartialfailureinlld;

import java.util.Objects;

/**
 * Startup/periodic recovery. It reads only durable state: every PENDING payment is reconciled with the provider
 * by key (lookup first, charge with the SAME key only if the provider has no record), then queued events are
 * published. Safe to run repeatedly and safe to crash in the middle of, because each step is idempotent.
 */
public final class Recovery {

    private final PaymentDb db;
    private final ChargeProvider provider;
    private final EventBus bus;

    public Recovery(PaymentDb db, ChargeProvider provider, EventBus bus) {
        this.db = Objects.requireNonNull(db, "db");
        this.provider = Objects.requireNonNull(provider, "provider");
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    public void runOnce(Crash crash) {
        for (PaymentDb.Payment p : db.pending()) {
            if (provider.lookup(p.id()).isEmpty()) {
                provider.charge(p.id(), p.amount());
            }
            crash.at("recovery-after-provider-before-record");
            db.markCaptured(p.id());
        }
        PaymentFlow.flushEvents(db, bus, crash);
    }
}
