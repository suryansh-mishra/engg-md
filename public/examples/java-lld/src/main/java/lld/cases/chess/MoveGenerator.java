package lld.cases.chess;

import java.util.ArrayList;
import java.util.List;

/**
 * Pseudo-legal move generation and attack detection. "Pseudo-legal" means the piece geometry and
 * blocking are right but the mover's own king may be left attacked; {@link ChessGame} filters that.
 * Not implemented: castling, en passant, underpromotion.
 */
final class MoveGenerator {
    private MoveGenerator() {
    }

    static List<Move> pseudoLegal(Board board, Color side) {
        List<Move> moves = new ArrayList<>(48);
        for (int rank = 0; rank < 8; rank++) {
            for (int file = 0; file < 8; file++) {
                Piece piece = board.at(file, rank);
                if (piece == null || piece.color() != side) {
                    continue;
                }
                switch (piece.type()) {
                    case PAWN -> pawnMoves(board, side, file, rank, moves);
                    default -> vectorMoves(board, piece, file, rank, moves);
                }
            }
        }
        return moves;
    }

    private static void pawnMoves(Board board, Color side, int file, int rank, List<Move> moves) {
        int step = side == Color.WHITE ? 1 : -1;
        int startRank = side == Color.WHITE ? 1 : 6;
        int ahead = rank + step;
        if (!Board.inBoard(file, ahead)) {
            return;
        }
        Square from = new Square(file, rank);
        if (board.at(file, ahead) == null) {
            moves.add(new Move(from, new Square(file, ahead)));
            if (rank == startRank && board.at(file, ahead + step) == null) {
                moves.add(new Move(from, new Square(file, ahead + step)));
            }
        }
        for (int sideways = -1; sideways <= 1; sideways += 2) {
            int targetFile = file + sideways;
            if (Board.inBoard(targetFile, ahead) && capturable(board.at(targetFile, ahead), side)) {
                moves.add(new Move(from, new Square(targetFile, ahead)));
            }
        }
    }

    private static void vectorMoves(Board board, Piece piece, int file, int rank, List<Move> moves) {
        Square from = new Square(file, rank);
        for (int[] vector : piece.type().vectors()) {
            int f = file + vector[0];
            int r = rank + vector[1];
            while (Board.inBoard(f, r)) {
                Piece target = board.at(f, r);
                if (target == null) {
                    moves.add(new Move(from, new Square(f, r)));
                } else {
                    if (capturable(target, piece.color())) {
                        moves.add(new Move(from, new Square(f, r)));
                    }
                    break;
                }
                if (!piece.type().slides()) {
                    break;
                }
                f += vector[0];
                r += vector[1];
            }
        }
    }

    /** An enemy piece other than a king: generation never produces a king capture. */
    private static boolean capturable(Piece target, Color mover) {
        return target != null && target.color() != mover && target.type() != PieceType.KING;
    }

    /** True if a piece of colour {@code by} attacks {@code target}; occupancy of the target is irrelevant. */
    static boolean isAttacked(Board board, Square target, Color by) {
        int file = target.file();
        int rank = target.rank();
        int pawnRank = by == Color.WHITE ? rank - 1 : rank + 1;
        for (int sideways = -1; sideways <= 1; sideways += 2) {
            if (isPiece(board, file + sideways, pawnRank, by, PieceType.PAWN)) {
                return true;
            }
        }
        for (int[] jump : Vectors.KNIGHT) {
            if (isPiece(board, file + jump[0], rank + jump[1], by, PieceType.KNIGHT)) {
                return true;
            }
        }
        for (int[] step : Vectors.ALL) {
            if (isPiece(board, file + step[0], rank + step[1], by, PieceType.KING)) {
                return true;
            }
        }
        return rayHits(board, file, rank, by, Vectors.STRAIGHT, PieceType.ROOK)
                || rayHits(board, file, rank, by, Vectors.DIAGONAL, PieceType.BISHOP);
    }

    private static boolean isPiece(Board board, int file, int rank, Color color, PieceType type) {
        if (!Board.inBoard(file, rank)) {
            return false;
        }
        Piece piece = board.at(file, rank);
        return piece != null && piece.color() == color && piece.type() == type;
    }

    private static boolean rayHits(Board board, int file, int rank, Color by, int[][] vectors, PieceType slider) {
        for (int[] vector : vectors) {
            int f = file + vector[0];
            int r = rank + vector[1];
            while (Board.inBoard(f, r)) {
                Piece piece = board.at(f, r);
                if (piece != null) {
                    if (piece.color() == by && (piece.type() == slider || piece.type() == PieceType.QUEEN)) {
                        return true;
                    }
                    break;
                }
                f += vector[0];
                r += vector[1];
            }
        }
        return false;
    }
}
