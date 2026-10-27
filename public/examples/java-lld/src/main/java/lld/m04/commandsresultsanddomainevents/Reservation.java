package lld.m04.commandsresultsanddomainevents;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import lld.m04.commandsresultsanddomainevents.CommandResult.Accepted;
import lld.m04.commandsresultsanddomainevents.CommandResult.Reason;
import lld.m04.commandsresultsanddomainevents.CommandResult.Rejected;

/**
 * A seat hold that is confirmed before it expires, or cancelled, or expires.
 *
 * <p>Invariants: status moves only HELD to one of CONFIRMED, CANCELLED, EXPIRED; a rejected
 * command changes nothing and records no event; every accepted command records exactly one
 * event, in order. Time is passed in by the caller, so the aggregate never reads a clock.
 *
 * <p>Thread safety: not thread-safe; one thread owns an instance at a time.
 */
public final class Reservation {

    public enum Status { HELD, CONFIRMED, CANCELLED, EXPIRED }

    private final String id;
    private final Instant expiresAt;
    private Status status = Status.HELD;
    private final List<ReservationEvent> pending = new ArrayList<>();

    private Reservation(String id, Instant expiresAt) {
        this.id = id;
        this.expiresAt = expiresAt;
    }

    public static Reservation hold(String id, int seats, Instant now, Duration holdFor) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(holdFor, "holdFor");
        if (id.isBlank() || seats <= 0 || holdFor.isZero() || holdFor.isNegative()) {
            throw new IllegalArgumentException("id must be non-blank, seats positive, hold duration positive");
        }
        Reservation reservation = new Reservation(id, now.plus(holdFor));
        reservation.pending.add(new ReservationEvent.Held(id, seats, reservation.expiresAt));
        return reservation;
    }

    public String id() {
        return id;
    }

    public Status status() {
        return status;
    }

    public CommandResult confirm(Instant now) {
        Objects.requireNonNull(now, "now");
        if (status != Status.HELD) {
            return new Rejected(Reason.ALREADY_FINISHED);
        }
        if (!now.isBefore(expiresAt)) {
            return new Rejected(Reason.HOLD_EXPIRED);
        }
        status = Status.CONFIRMED;
        pending.add(new ReservationEvent.Confirmed(id, now));
        return new Accepted(status);
    }

    public CommandResult cancel(Instant now, String reason) {
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(reason, "reason");
        if (status != Status.HELD) {
            return new Rejected(Reason.ALREADY_FINISHED);
        }
        status = Status.CANCELLED;
        pending.add(new ReservationEvent.Cancelled(id, now, reason));
        return new Accepted(status);
    }

    /** Move a due hold to EXPIRED. Called by a sweeper; confirming late is rejected, not silently expired. */
    public CommandResult expireIfDue(Instant now) {
        Objects.requireNonNull(now, "now");
        if (status != Status.HELD) {
            return new Rejected(Reason.NOT_HELD);
        }
        if (now.isBefore(expiresAt)) {
            return new Rejected(Reason.NOT_YET_DUE);
        }
        status = Status.EXPIRED;
        pending.add(new ReservationEvent.Expired(id, now));
        return new Accepted(status);
    }

    /** Hand over the recorded events and forget them. The caller now owns delivering them. */
    public List<ReservationEvent> pullEvents() {
        List<ReservationEvent> drained = List.copyOf(pending);
        pending.clear();
        return drained;
    }
}
