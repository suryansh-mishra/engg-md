package lld.cases.chess;

/** Why a move was refused. A refused move never changes the game. */
public final class IllegalMoveException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public enum Reason {
        GAME_OVER,
        EMPTY_SQUARE,
        NOT_YOUR_PIECE,
        ILLEGAL_GEOMETRY,
        KING_LEFT_IN_CHECK
    }

    private final Reason reason;

    public IllegalMoveException(Reason reason, Move move) {
        super(reason + ": " + move);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
