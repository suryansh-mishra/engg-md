package lld.cases.booking;

/** Immutable result of {@link BookingService#confirm}. */
public record Booking(BookingId id, String resourceId, Interval interval, String owner) { }
