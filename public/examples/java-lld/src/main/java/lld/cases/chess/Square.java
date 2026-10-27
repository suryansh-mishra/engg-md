package lld.cases.chess;

/** A board square. {@code file} 0..7 is a..h and {@code rank} 0..7 is 1..8. */
public record Square(int file, int rank) {
    public Square {
        if (file < 0 || file > 7 || rank < 0 || rank > 7) {
            throw new IllegalArgumentException("off the board: file " + file + ", rank " + rank);
        }
    }

    /** Parses algebraic notation such as "e4". */
    public static Square of(String algebraic) {
        if (algebraic == null || algebraic.length() != 2) {
            throw new IllegalArgumentException("not a square: " + algebraic);
        }
        return new Square(algebraic.charAt(0) - 'a', algebraic.charAt(1) - '1');
    }

    @Override
    public String toString() {
        return "" + (char) ('a' + file) + (char) ('1' + rank);
    }
}
