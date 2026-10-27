package lld.cases.chess;

public record Piece(Color color, PieceType type) {
    public Piece {
        if (color == null || type == null) {
            throw new IllegalArgumentException("color and type are required");
        }
    }

    /** FEN letter: upper case for white, lower case for black. */
    public char fen() {
        char letter = type.letter();
        return color == Color.WHITE ? Character.toUpperCase(letter) : letter;
    }

    static Piece fromFen(char letter) {
        Color color = Character.isUpperCase(letter) ? Color.WHITE : Color.BLACK;
        return new Piece(color, PieceType.fromLetter(letter));
    }
}
