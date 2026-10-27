package lld.m11.dedupeoutboxandsideeffects;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * SIMULATED durable storage for a service: an orders table and an outbox table that change together or not at
 * all. "Durable" here only means the object outlives any relay, flow or consumer instance that a test discards
 * to imitate a crash. It is not a database and proves nothing about real commit protocols.
 */
public final class OutboxDb {

    public record OutboxRow(String id, String orderId, long amount, boolean sent) {
    }

    private final Map<String, Long> orders = new LinkedHashMap<>();
    private final Map<String, OutboxRow> outbox = new LinkedHashMap<>();

    /** Inserts the order and its outbox row as one unit; a crash at {@code before-commit} leaves neither. */
    public synchronized void placeOrder(String orderId, long amount, Crash crash) {
        Objects.requireNonNull(orderId, "orderId");
        if (orders.containsKey(orderId)) {
            throw new IllegalStateException("duplicate order " + orderId);
        }
        OutboxRow row = new OutboxRow("evt-" + orderId, orderId, amount, false);
        crash.at("before-commit");
        orders.put(orderId, amount);
        outbox.put(row.id(), row);
    }

    /** Only the order table. Used by the dual-write flow, where the event is sent outside the database. */
    public synchronized void insertOrderOnly(String orderId, long amount) {
        if (orders.putIfAbsent(orderId, amount) != null) {
            throw new IllegalStateException("duplicate order " + orderId);
        }
    }

    public synchronized List<OutboxRow> unsent() {
        List<OutboxRow> rows = new ArrayList<>();
        for (OutboxRow r : outbox.values()) {
            if (!r.sent()) {
                rows.add(r);
            }
        }
        return rows;
    }

    public synchronized void markSent(String rowId) {
        OutboxRow r = outbox.get(rowId);
        outbox.put(rowId, new OutboxRow(r.id(), r.orderId(), r.amount(), true));
    }

    public synchronized boolean hasOrder(String orderId) {
        return orders.containsKey(orderId);
    }

    public synchronized int outboxSize() {
        return outbox.size();
    }
}
