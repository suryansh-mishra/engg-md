package lld.m04.invariantsandillegalstates;

import java.time.Instant;
import java.util.Objects;

/**
 * A shipment is in exactly one of four states, and each state carries only the data that
 * state can have.
 *
 * <p>Class invariants (every instance, always):
 * <ul>
 *   <li>{@link Dispatched} has a non-blank tracking number and a dispatch time.</li>
 *   <li>{@link Delivered} has the same data and a delivery time that is not before dispatch.</li>
 *   <li>{@link Cancelled} has a non-blank reason and no tracking number.</li>
 *   <li>Only {@link Created} can be dispatched or cancelled; only {@link Dispatched} can be delivered.</li>
 * </ul>
 * All implementations are immutable records, so they are safe to share between threads.
 */
public sealed interface Shipment {

    String id();

    static Created create(String id) {
        return new Created(id);
    }

    record Created(String id) implements Shipment {
        public Created {
            requireText(id, "id");
        }

        public Dispatched dispatch(String trackingNumber, Instant at) {
            return new Dispatched(id, trackingNumber, at);
        }

        public Cancelled cancel(String reason) {
            return new Cancelled(id, reason);
        }
    }

    record Dispatched(String id, String trackingNumber, Instant dispatchedAt) implements Shipment {
        public Dispatched {
            requireText(id, "id");
            requireText(trackingNumber, "trackingNumber");
            Objects.requireNonNull(dispatchedAt, "dispatchedAt");
        }

        public Delivered deliver(Instant at) {
            return new Delivered(id, trackingNumber, dispatchedAt, at);
        }
    }

    record Delivered(String id, String trackingNumber, Instant dispatchedAt, Instant deliveredAt) implements Shipment {
        public Delivered {
            requireText(id, "id");
            requireText(trackingNumber, "trackingNumber");
            Objects.requireNonNull(dispatchedAt, "dispatchedAt");
            Objects.requireNonNull(deliveredAt, "deliveredAt");
            if (deliveredAt.isBefore(dispatchedAt)) {
                throw new IllegalArgumentException("delivered at " + deliveredAt + " before dispatch at " + dispatchedAt);
            }
        }
    }

    record Cancelled(String id, String reason) implements Shipment {
        public Cancelled {
            requireText(id, "id");
            requireText(reason, "reason");
        }
    }

    private static void requireText(String text, String name) {
        Objects.requireNonNull(text, name);
        if (text.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
