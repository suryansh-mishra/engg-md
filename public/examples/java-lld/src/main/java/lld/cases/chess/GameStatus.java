package lld.cases.chess;

/** Result of evaluating the position for the side to move. */
public enum GameStatus {
    ONGOING,
    CHECK,
    CHECKMATE,
    STALEMATE
}
