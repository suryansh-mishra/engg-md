package lld.m06.publicapisurfaceandminimalinterfaces;

import java.util.Objects;

/** Immutable snapshot of a hold. Changing a hold produces a new value; callers never share mutable state. */
public record Hold(String holdId, String seatId, String customerId, HoldState state) {

    public Hold {
        Objects.requireNonNull(holdId, "holdId");
        Objects.requireNonNull(seatId, "seatId");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(state, "state");
    }

    Hold withState(HoldState next) {
        return new Hold(holdId, seatId, customerId, next);
    }
}
