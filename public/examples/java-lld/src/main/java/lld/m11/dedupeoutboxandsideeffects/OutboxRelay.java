package lld.m11.dedupeoutboxandsideeffects;

import java.util.Objects;

/**
 * Publishes unsent outbox rows. Delivery is at-least-once by construction: the row is marked sent only after
 * the provider call returns, so a crash or an unknown outcome in between makes the next run send it again.
 * Nothing here (not even synchronized code) prevents two relay instances from reading the same row.
 */
public final class OutboxRelay {

    private final OutboxDb db;
    private final Provider provider;

    public OutboxRelay(OutboxDb db, Provider provider) {
        this.db = Objects.requireNonNull(db, "db");
        this.provider = Objects.requireNonNull(provider, "provider");
    }

    /** @return rows fully processed in this run; an exception leaves the current row unsent */
    public int runOnce(Crash crash) {
        int done = 0;
        for (OutboxDb.OutboxRow row : db.unsent()) {
            crash.at("before-send");
            provider.send(row.id(), row.amount());
            crash.at("after-send-before-mark");
            db.markSent(row.id());
            done++;
        }
        return done;
    }
}
