package lld.m11.conditionalupdatesversioningandlocks;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Analogue of an exclusion constraint such as {@code EXCLUDE USING GIST (room WITH =, during WITH &&)}:
 * two bookings of the same room may not overlap. The check and the insert are one atomic step, which is the
 * whole point; a separate "is it free?" query followed by an insert would race. Half-open intervals
 * [start, end). Thread-safe via synchronization on the instance.
 */
public final class NoOverlapBookings {

    public record Booking(String room, int start, int end) {
        public Booking {
            Objects.requireNonNull(room, "room");
            if (start >= end) {
                throw new IllegalArgumentException("start must be < end");
            }
        }

        boolean overlaps(Booking other) {
            return room.equals(other.room) && start < other.end && other.start < end;
        }
    }

    public static final class OverlapException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public OverlapException(Booking b) {
            super("overlaps an existing booking: " + b);
        }
    }

    private final List<Booking> accepted = new ArrayList<>();

    public synchronized void book(Booking candidate) {
        for (Booking existing : accepted) {
            if (existing.overlaps(candidate)) {
                throw new OverlapException(candidate);
            }
        }
        accepted.add(candidate);
    }

    public synchronized int size() {
        return accepted.size();
    }
}
