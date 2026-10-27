package lld.m06.publicapisurfaceandminimalinterfaces;

/** The requested seat is already held or confirmed by someone. An expected business outcome, so unchecked. */
public final class SeatTakenException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String seatId;

    public SeatTakenException(String seatId) {
        super("seat already taken: " + seatId);
        this.seatId = seatId;
    }

    public String seatId() {
        return seatId;
    }
}
