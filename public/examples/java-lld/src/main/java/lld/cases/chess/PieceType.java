package lld.cases.chess;

/**
 * Piece kinds with their movement data. Steppers and sliders are described by direction vectors
 * {file, rank}; the pawn is the one special case and is handled in {@link MoveGenerator}.
 */
public enum PieceType {
    KING('k', false, Vectors.ALL),
    QUEEN('q', true, Vectors.ALL),
    ROOK('r', true, Vectors.STRAIGHT),
    BISHOP('b', true, Vectors.DIAGONAL),
    KNIGHT('n', false, Vectors.KNIGHT),
    PAWN('p', false, Vectors.NONE);

    private final char letter;
    private final boolean slides;
    private final int[][] vectors;

    PieceType(char letter, boolean slides, int[][] vectors) {
        this.letter = letter;
        this.slides = slides;
        this.vectors = vectors;
    }

    /** Lower-case FEN letter. */
    public char letter() {
        return letter;
    }

    boolean slides() {
        return slides;
    }

    int[][] vectors() {
        return vectors;
    }

    static PieceType fromLetter(char letter) {
        for (PieceType type : values()) {
            if (type.letter == Character.toLowerCase(letter)) {
                return type;
            }
        }
        throw new IllegalArgumentException("not a piece letter: " + letter);
    }
}
