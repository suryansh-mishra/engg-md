package lld.cases.parking;

/** Identity of a ticket within one lot. Values start at 1 and are never reused. */
public record TicketId(long value) {
    public TicketId {
        if (value <= 0) {
            throw new IllegalArgumentException("ticket id must be positive: " + value);
        }
    }
}
