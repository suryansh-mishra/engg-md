package lld.cases.booking;

import java.time.Instant;

/** Immutable result of {@link BookingService#hold}. The hold is valid while {@code now < expiresAt}. */
public record Hold(BookingId id, String resourceId, Interval interval, String owner, Instant expiresAt) { }
