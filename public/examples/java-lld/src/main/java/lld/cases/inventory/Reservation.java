package lld.cases.inventory;

import java.time.Instant;
import java.util.List;

/** Immutable snapshot of a reservation. Lines are sorted by SKU. */
public record Reservation(ReservationId id, List<ReservationLine> lines, Instant expiresAt, ReservationStatus status) {
    public Reservation {
        lines = List.copyOf(lines);
    }
}
