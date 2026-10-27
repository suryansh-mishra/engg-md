package lld.cases.parking;

import java.time.Duration;
import java.time.Instant;

/** Result of a successful exit. Immutable. */
public record Receipt(Ticket ticket, Instant exitTime, Duration parked, Money fee) {
}
