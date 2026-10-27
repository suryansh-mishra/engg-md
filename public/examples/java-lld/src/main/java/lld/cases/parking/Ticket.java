package lld.cases.parking;

import java.time.Instant;

/** Proof of entry. Immutable value; the lot, not the ticket, knows whether it is still active. */
public record Ticket(TicketId id, String plate, VehicleSize vehicleSize, Spot spot, Instant entryTime) {
    public Ticket {
        if (id == null || plate == null || vehicleSize == null || spot == null || entryTime == null) {
            throw new NullPointerException("ticket fields must not be null");
        }
        if (!vehicleSize.fitsIn(spot.size())) {
            throw new IllegalArgumentException(vehicleSize + " does not fit in " + spot);
        }
    }
}
