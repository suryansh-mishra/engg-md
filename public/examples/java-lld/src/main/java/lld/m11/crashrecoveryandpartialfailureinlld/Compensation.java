package lld.m11.crashrecoveryandpartialfailureinlld;

import java.util.Objects;

/**
 * Undoing a captured payment is a NEW business fact, not a rollback: the original charge line stays in the
 * ledger and a refund line is appended. The provider refund carries a stable key so that retrying after an
 * unknown outcome cannot refund twice; the ledger line is appended only once the provider call returned.
 */
public final class Compensation {

    private final PaymentDb db;
    private final ChargeProvider provider;

    public Compensation(PaymentDb db, ChargeProvider provider) {
        this.db = Objects.requireNonNull(db, "db");
        this.provider = Objects.requireNonNull(provider, "provider");
    }

    public void refund(String paymentId) {
        PaymentDb.Payment p = db.find(paymentId).orElseThrow(() -> new IllegalArgumentException("unknown payment " + paymentId));
        if (p.state() != PaymentDb.State.CAPTURED) {
            throw new IllegalStateException("only a captured payment can be refunded: " + paymentId);
        }
        String key = "refund-" + paymentId;
        provider.refund(key, p.amount());
        String line = "refund " + paymentId + " -" + p.amount();
        if (!db.ledger().contains(line)) {
            db.appendLedger(line);
        }
    }
}
