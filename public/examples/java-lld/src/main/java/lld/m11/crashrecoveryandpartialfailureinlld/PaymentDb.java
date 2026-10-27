package lld.m11.crashrecoveryandpartialfailureinlld;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * SIMULATED durable storage: payments, the events to publish, and an append-only ledger. It outlives any flow or
 * recovery instance a test discards to imitate a crash. {@link #markCaptured} changes the payment and adds its
 * event as one unit, the way one database transaction would. This is not a database.
 */
public final class PaymentDb {

    public enum State { PENDING, CAPTURED }

    public record Payment(String id, long amount, State state) {
    }

    public record Event(String id, String paymentId, boolean published) {
    }

    private final Map<String, Payment> payments = new LinkedHashMap<>();
    private final Map<String, Event> events = new LinkedHashMap<>();
    private final List<String> ledger = new ArrayList<>();

    /** Idempotent: a repeated id returns the stored row; a different amount under the same id is a bug. */
    public synchronized Payment recordIntent(String id, long amount) {
        Payment existing = payments.get(id);
        if (existing != null) {
            if (existing.amount() != amount) {
                throw new IllegalStateException("payment " + id + " already exists with another amount");
            }
            return existing;
        }
        Payment created = new Payment(id, amount, State.PENDING);
        payments.put(id, created);
        return created;
    }

    /** Payment becomes CAPTURED, its event is queued and the ledger gains a line, all at once. Idempotent. */
    public synchronized void markCaptured(String id) {
        Payment p = payments.get(id);
        if (p.state() == State.CAPTURED) {
            return;
        }
        payments.put(id, new Payment(id, p.amount(), State.CAPTURED));
        events.put("evt-" + id, new Event("evt-" + id, id, false));
        ledger.add("charge " + id + " +" + p.amount());
    }

    public synchronized Optional<Payment> find(String id) {
        return Optional.ofNullable(payments.get(id));
    }

    public synchronized List<Payment> pending() {
        return payments.values().stream().filter(p -> p.state() == State.PENDING).toList();
    }

    public synchronized List<Event> unpublished() {
        return events.values().stream().filter(e -> !e.published()).toList();
    }

    public synchronized void markPublished(String eventId) {
        Event e = events.get(eventId);
        events.put(eventId, new Event(e.id(), e.paymentId(), true));
    }

    /** Appends a compensating line. History is never rewritten. */
    public synchronized void appendLedger(String line) {
        ledger.add(line);
    }

    public synchronized List<String> ledger() {
        return List.copyOf(ledger);
    }
}
