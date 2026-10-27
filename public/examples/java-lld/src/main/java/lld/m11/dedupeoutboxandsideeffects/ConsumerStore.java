package lld.m11.dedupeoutboxandsideeffects;

import java.util.HashSet;
import java.util.Set;

/**
 * SIMULATED durable state on the consuming side: a dedupe table of message ids and a balance the messages
 * affect. {@link #markSeenAndApply} stands for one database transaction containing the dedupe insert and the
 * business effect; the two single-step methods exist so tests can show the orderings that go wrong.
 */
public final class ConsumerStore {

    private final Set<String> seen = new HashSet<>();
    private long total;

    public synchronized boolean isSeen(String messageId) {
        return seen.contains(messageId);
    }

    /** @return true when the id was new (analogue of INSERT ... ON CONFLICT DO NOTHING affecting one row) */
    public synchronized boolean markSeen(String messageId) {
        return seen.add(messageId);
    }

    public synchronized void apply(long amount) {
        total = Math.addExact(total, amount);
    }

    /** @return true when applied, false when the id was already recorded */
    public synchronized boolean markSeenAndApply(String messageId, long amount, Crash crash) {
        if (seen.contains(messageId)) {
            return false;
        }
        crash.at("before-commit");
        seen.add(messageId);
        total = Math.addExact(total, amount);
        return true;
    }

    /** Models a retention job deleting an old dedupe row. */
    public synchronized void forget(String messageId) {
        seen.remove(messageId);
    }

    public synchronized long total() {
        return total;
    }

    /** A consumer that remembers ids only in its own heap, so a restart empties it. */
    public static final class VolatileDedupe {
        private final Set<String> seenInHeap = new HashSet<>();
        private final ConsumerStore store;

        public VolatileDedupe(ConsumerStore store) {
            this.store = store;
        }

        public void handle(String messageId, long amount) {
            if (seenInHeap.add(messageId)) {
                store.apply(amount);
            }
        }
    }
}
