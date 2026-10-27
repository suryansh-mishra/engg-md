package lld.m11.dedupeoutboxandsideeffects;

/**
 * The tempting design: write the order, then call the provider (or the reverse). Two systems, no shared commit,
 * so a crash between the two steps leaves one of them done and the other not. Kept as the counter-example.
 */
public final class DualWriteOrderFlow {

    private final OutboxDb db;
    private final Provider provider;

    public DualWriteOrderFlow(OutboxDb db, Provider provider) {
        this.db = db;
        this.provider = provider;
    }

    public void place(String orderId, long amount, boolean publishFirst, Crash crash) {
        if (publishFirst) {
            provider.send("evt-" + orderId, amount);
            crash.at("between-steps");
            db.insertOrderOnly(orderId, amount);
        } else {
            db.insertOrderOnly(orderId, amount);
            crash.at("between-steps");
            provider.send("evt-" + orderId, amount);
        }
    }
}
