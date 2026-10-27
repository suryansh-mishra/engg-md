package lld.m04.commandsresultsanddomainevents;

import java.time.Instant;

/** Facts that happened to a reservation. Immutable data; safe to hand to any thread. */
public sealed interface ReservationEvent {

    String reservationId();

    record Held(String reservationId, int seats, Instant expiresAt) implements ReservationEvent {
    }

    record Confirmed(String reservationId, Instant at) implements ReservationEvent {
    }

    record Cancelled(String reservationId, Instant at, String reason) implements ReservationEvent {
    }

    record Expired(String reservationId, Instant at) implements ReservationEvent {
    }
}
