package lld.cases.chess;

/**
 * A move from one square to another. A pawn that reaches the last rank always becomes a queen, so no
 * promotion piece is carried here; see the lesson's extension section.
 */
public record Move(Square from, Square to) {
    public Move {
        if (from == null || to == null) {
            throw new IllegalArgumentException("from and to are required");
        }
    }

    /** Parses coordinate notation such as "e2e4". */
    public static Move parse(String coordinate) {
        if (coordinate == null || coordinate.length() != 4) {
            throw new IllegalArgumentException("not a move: " + coordinate);
        }
        return new Move(Square.of(coordinate.substring(0, 2)), Square.of(coordinate.substring(2)));
    }

    @Override
    public String toString() {
        return from.toString() + to;
    }
}
