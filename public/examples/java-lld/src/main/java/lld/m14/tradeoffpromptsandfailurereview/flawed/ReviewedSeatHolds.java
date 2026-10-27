package lld.m14.tradeoffpromptsandfailurereview.flawed;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The corrected counterpart of {@link FlawedSeatHolds}. One lock guards all seat state; amounts
 * are whole cents; time comes from an injected {@link Clock}; seat state is one enum so illegal
 * combinations cannot be represented; payment failure is a distinct result. The gateway is called
 * while holding the lock, which is simple and correct but serializes all seats during a charge;
 * a production design would add a PAYING state and charge outside the lock.
 */
public final class ReviewedSeatHolds {

    public enum State { FREE, HELD, SOLD }

    public sealed interface ConfirmResult {
        record Confirmed(String seat, long priceCents) implements ConfirmResult {}
        record PaymentFailed(String seat, String reason) implements ConfirmResult {}
        record NoValidHold(String seat) implements ConfirmResult {}
    }

    public static class PaymentException extends Exception {
        public PaymentException(String message) {
            super(message);
        }
    }

    public interface PaymentGateway {
        void charge(String user, long cents) throws PaymentException;
    }

    private record Seat(State state, String holder, Instant expiresAt, long priceCents) {
        Seat withState(State s, String h, Instant e) {
            return new Seat(s, h, e, priceCents);
        }
    }

    private final Object lock = new Object();
    private final Map<String, Seat> seats = new HashMap<>(); // guarded by lock
    private final List<String> audit = new ArrayList<>(); // guarded by lock
    private final PaymentGateway gateway;
    private final Clock clock;

    public ReviewedSeatHolds(PaymentGateway gateway, Clock clock) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void addSeat(String seatId, long priceCents) {
        if (priceCents < 0) {
            throw new IllegalArgumentException("negative price");
        }
        synchronized (lock) {
            seats.put(seatId, new Seat(State.FREE, null, null, priceCents));
        }
    }

    /** @return true if this caller now holds the seat; false if it is held or sold (an expected outcome, not an error) */
    public boolean hold(String seatId, String user, Duration ttl) {
        synchronized (lock) {
            Seat seat = requireSeat(seatId);
            expireIfDue(seatId, seat);
            seat = seats.get(seatId);
            if (seat.state() != State.FREE) {
                return false;
            }
            seats.put(seatId, seat.withState(State.HELD, user, clock.instant().plus(ttl)));
            audit.add("hold " + seatId + " by " + user);
            return true;
        }
    }

    public ConfirmResult confirm(String seatId, String user) {
        synchronized (lock) {
            Seat seat = requireSeat(seatId);
            expireIfDue(seatId, seat);
            seat = seats.get(seatId);
            if (seat.state() != State.HELD || !seat.holder().equals(user)) {
                return new ConfirmResult.NoValidHold(seatId);
            }
            try {
                gateway.charge(user, seat.priceCents());
            } catch (PaymentException e) {
                audit.add("payment failed " + seatId + ": " + e.getMessage());
                return new ConfirmResult.PaymentFailed(seatId, e.getMessage());
            }
            seats.put(seatId, seat.withState(State.SOLD, user, null));
            audit.add("confirm " + seatId + " by " + user);
            return new ConfirmResult.Confirmed(seatId, seat.priceCents());
        }
    }

    public void sweepExpired() {
        synchronized (lock) {
            for (String id : List.copyOf(seats.keySet())) {
                expireIfDue(id, seats.get(id));
            }
        }
    }

    public State stateOf(String seatId) {
        synchronized (lock) {
            Seat seat = requireSeat(seatId);
            expireIfDue(seatId, seat);
            return seats.get(seatId).state();
        }
    }

    public long totalCents(List<String> seatIds) {
        synchronized (lock) {
            long total = 0;
            for (String id : seatIds) {
                total += requireSeat(id).priceCents();
            }
            return total;
        }
    }

    public List<String> auditLog() {
        synchronized (lock) {
            return List.copyOf(audit);
        }
    }

    private Seat requireSeat(String seatId) {
        Seat seat = seats.get(seatId);
        if (seat == null) {
            throw new IllegalArgumentException("unknown seat: " + seatId);
        }
        return seat;
    }

    private void expireIfDue(String seatId, Seat seat) {
        if (seat.state() == State.HELD && !clock.instant().isBefore(seat.expiresAt())) {
            seats.put(seatId, seat.withState(State.FREE, null, null));
            audit.add("expire " + seatId);
        }
    }
}
