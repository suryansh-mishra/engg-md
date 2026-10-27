package lld.m06.publicapisurfaceandminimalinterfaces;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Thread safety: every method is synchronized on this instance, so each call is one atomic step. */
final class InMemorySeatDesk implements SeatDesk {

    private final Set<String> seats;
    private final Map<String, Hold> holdsById = new HashMap<>();
    private final Map<String, String> activeHoldBySeat = new HashMap<>();
    private long nextId = 1;

    InMemorySeatDesk(Set<String> seatIds) {
        Objects.requireNonNull(seatIds, "seatIds");
        this.seats = Set.copyOf(seatIds);
    }

    @Override
    public synchronized Hold hold(String seatId, String customerId) {
        requireText(seatId, "seatId");
        requireText(customerId, "customerId");
        if (!seats.contains(seatId)) {
            throw new IllegalArgumentException("unknown seat: " + seatId);
        }
        if (activeHoldBySeat.containsKey(seatId)) {
            throw new SeatTakenException(seatId);
        }
        Hold hold = new Hold("h-" + nextId++, seatId, customerId, HoldState.HELD);
        holdsById.put(hold.holdId(), hold);
        activeHoldBySeat.put(seatId, hold.holdId());
        return hold;
    }

    @Override
    public synchronized Hold confirm(String holdId) {
        Hold current = existing(holdId);
        if (current.state() != HoldState.HELD) {
            throw new IllegalStateException("hold " + holdId + " is " + current.state() + ", not HELD");
        }
        Hold confirmed = current.withState(HoldState.CONFIRMED);
        holdsById.put(holdId, confirmed);
        return confirmed;
    }

    @Override
    public synchronized void release(String holdId) {
        Hold current = existing(holdId);
        if (current.state() == HoldState.RELEASED) {
            return;
        }
        if (current.state() == HoldState.CONFIRMED) {
            throw new IllegalStateException("hold " + holdId + " is already CONFIRMED");
        }
        holdsById.put(holdId, current.withState(HoldState.RELEASED));
        activeHoldBySeat.remove(current.seatId());
    }

    @Override
    public synchronized Optional<Hold> find(String holdId) {
        requireText(holdId, "holdId");
        return Optional.ofNullable(holdsById.get(holdId));
    }

    private Hold existing(String holdId) {
        requireText(holdId, "holdId");
        Hold hold = holdsById.get(holdId);
        if (hold == null) {
            throw new IllegalArgumentException("unknown hold: " + holdId);
        }
        return hold;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
