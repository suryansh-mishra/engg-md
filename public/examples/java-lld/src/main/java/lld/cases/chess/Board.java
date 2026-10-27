package lld.cases.chess;

/** Mutable 8x8 grid. Package-private: only {@link ChessGame} mutates a board, and only through make/unmake. */
final class Board {
    private final Piece[] squares = new Piece[64];

    static boolean inBoard(int file, int rank) {
        return file >= 0 && file < 8 && rank >= 0 && rank < 8;
    }

    Piece at(int file, int rank) {
        return squares[rank * 8 + file];
    }

    Piece at(Square square) {
        return at(square.file(), square.rank());
    }

    void put(Square square, Piece piece) {
        squares[square.rank() * 8 + square.file()] = piece;
    }

    void put(int file, int rank, Piece piece) {
        squares[rank * 8 + file] = piece;
    }

    Square kingSquare(Color color) {
        for (int rank = 0; rank < 8; rank++) {
            for (int file = 0; file < 8; file++) {
                Piece piece = at(file, rank);
                if (piece != null && piece.color() == color && piece.type() == PieceType.KING) {
                    return new Square(file, rank);
                }
            }
        }
        throw new IllegalStateException("no " + color + " king on the board");
    }
}
