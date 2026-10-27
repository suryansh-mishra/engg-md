package lld.cases.chess;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * One game of chess with legality checking, check, checkmate, stalemate and undo.
 *
 * <p>Implemented: piece movement and captures, turn order, "a move may not leave your own king in
 * check", check/checkmate/stalemate detection, promotion to a queen, undo. Not implemented, and
 * specified as extensions in the lesson: castling, en passant, underpromotion, draws by repetition,
 * the fifty-move rule and insufficient material. Because en passant is missing, a position where an
 * en passant capture is the only escape from check would be misreported as checkmate.
 *
 * <p>Thread safety: none. A game is a single-writer object; wrap it in {@link SharedGame} to share it.
 */
public final class ChessGame {
    private static final String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    private record UndoRecord(Move move, Piece moved, Piece captured) {
    }

    private final Board board;
    private Color sideToMove;
    private final Deque<UndoRecord> history = new ArrayDeque<>();

    private ChessGame(Board board, Color sideToMove) {
        this.board = board;
        this.sideToMove = sideToMove;
    }

    public static ChessGame newGame() {
        return fromFen(START);
    }

    /**
     * Builds a position from the piece-placement and side-to-move FEN fields. Later fields (castling
     * rights, en passant square, clocks) are accepted and ignored because those rules are not
     * implemented. Rejects positions that cannot occur: not exactly one king per side, a pawn on the
     * first or last rank, or the side that is not to move already in check.
     */
    public static ChessGame fromFen(String fen) {
        if (fen == null) {
            throw new IllegalArgumentException("fen is required");
        }
        String[] fields = fen.trim().split("\\s+");
        if (fields.length < 2) {
            throw new IllegalArgumentException("fen needs placement and side to move: " + fen);
        }
        Board board = parsePlacement(fields[0]);
        Color side = switch (fields[1]) {
            case "w" -> Color.WHITE;
            case "b" -> Color.BLACK;
            default -> throw new IllegalArgumentException("side to move must be w or b: " + fields[1]);
        };
        validate(board, side);
        return new ChessGame(board, side);
    }

    private static Board parsePlacement(String placement) {
        String[] ranks = placement.split("/", -1);
        if (ranks.length != 8) {
            throw new IllegalArgumentException("expected 8 ranks: " + placement);
        }
        Board board = new Board();
        for (int i = 0; i < 8; i++) {
            int rank = 7 - i;
            int file = 0;
            for (char c : ranks[i].toCharArray()) {
                if (c >= '1' && c <= '8') {
                    file += c - '0';
                } else {
                    if (file > 7) {
                        throw new IllegalArgumentException("rank too long: " + ranks[i]);
                    }
                    board.put(file, rank, Piece.fromFen(c));
                    file++;
                }
            }
            if (file != 8) {
                throw new IllegalArgumentException("rank does not have 8 files: " + ranks[i]);
            }
        }
        return board;
    }

    private static void validate(Board board, Color sideToMove) {
        int whiteKings = 0;
        int blackKings = 0;
        for (int rank = 0; rank < 8; rank++) {
            for (int file = 0; file < 8; file++) {
                Piece piece = board.at(file, rank);
                if (piece == null) {
                    continue;
                }
                if (piece.type() == PieceType.KING) {
                    if (piece.color() == Color.WHITE) {
                        whiteKings++;
                    } else {
                        blackKings++;
                    }
                }
                if (piece.type() == PieceType.PAWN && (rank == 0 || rank == 7)) {
                    throw new IllegalArgumentException("pawn on the first or last rank");
                }
            }
        }
        if (whiteKings != 1 || blackKings != 1) {
            throw new IllegalArgumentException("need exactly one king per side");
        }
        Color waiting = sideToMove.opposite();
        if (MoveGenerator.isAttacked(board, board.kingSquare(waiting), sideToMove)) {
            throw new IllegalArgumentException(waiting + " is in check but it is " + sideToMove + "'s move");
        }
    }

    public Color sideToMove() {
        return sideToMove;
    }

    public Optional<Piece> pieceAt(Square square) {
        return Optional.ofNullable(board.at(square));
    }

    /** All legal moves for the side to move. */
    public List<Move> legalMoves() {
        List<Move> legal = new ArrayList<>();
        for (Move move : MoveGenerator.pseudoLegal(board, sideToMove)) {
            if (leavesKingSafe(move)) {
                legal.add(move);
            }
        }
        return legal;
    }

    public List<Move> legalMovesFrom(Square from) {
        return legalMoves().stream().filter(move -> move.from().equals(from)).toList();
    }

    private boolean hasLegalMove() {
        for (Move move : MoveGenerator.pseudoLegal(board, sideToMove)) {
            if (leavesKingSafe(move)) {
                return true;
            }
        }
        return false;
    }

    /** Make the move, ask whether the mover's king is attacked, unmake. */
    private boolean leavesKingSafe(Move move) {
        Color mover = sideToMove;
        UndoRecord record = apply(move);
        boolean safe = !MoveGenerator.isAttacked(board, board.kingSquare(mover), mover.opposite());
        revert(record);
        return safe;
    }

    private UndoRecord apply(Move move) {
        Piece moved = board.at(move.from());
        Piece captured = board.at(move.to());
        Piece placed = moved;
        boolean lastRank = move.to().rank() == (moved.color() == Color.WHITE ? 7 : 0);
        if (moved.type() == PieceType.PAWN && lastRank) {
            placed = new Piece(moved.color(), PieceType.QUEEN);
        }
        board.put(move.to(), placed);
        board.put(move.from(), null);
        return new UndoRecord(move, moved, captured);
    }

    private void revert(UndoRecord record) {
        board.put(record.move().from(), record.moved());
        board.put(record.move().to(), record.captured());
    }

    /** Plays a legal move for the side to move, or throws {@link IllegalMoveException} and changes nothing. */
    public void play(Move move) {
        if (!hasLegalMove()) {
            throw new IllegalMoveException(IllegalMoveException.Reason.GAME_OVER, move);
        }
        Piece piece = board.at(move.from());
        if (piece == null) {
            throw new IllegalMoveException(IllegalMoveException.Reason.EMPTY_SQUARE, move);
        }
        if (piece.color() != sideToMove) {
            throw new IllegalMoveException(IllegalMoveException.Reason.NOT_YOUR_PIECE, move);
        }
        if (!MoveGenerator.pseudoLegal(board, sideToMove).contains(move)) {
            throw new IllegalMoveException(IllegalMoveException.Reason.ILLEGAL_GEOMETRY, move);
        }
        if (!leavesKingSafe(move)) {
            throw new IllegalMoveException(IllegalMoveException.Reason.KING_LEFT_IN_CHECK, move);
        }
        history.push(apply(move));
        sideToMove = sideToMove.opposite();
    }

    /** Takes back the last move and returns it; {@link IllegalStateException} if there is none. */
    public Move undo() {
        UndoRecord record = history.poll();
        if (record == null) {
            throw new IllegalStateException("nothing to undo");
        }
        revert(record);
        sideToMove = sideToMove.opposite();
        return record.move();
    }

    public int movesPlayed() {
        return history.size();
    }

    public boolean inCheck() {
        return MoveGenerator.isAttacked(board, board.kingSquare(sideToMove), sideToMove.opposite());
    }

    public GameStatus status() {
        boolean check = inCheck();
        boolean canMove = hasLegalMove();
        if (canMove) {
            return check ? GameStatus.CHECK : GameStatus.ONGOING;
        }
        return check ? GameStatus.CHECKMATE : GameStatus.STALEMATE;
    }

    /** The winner, present only after checkmate: the side that is not to move. */
    public Optional<Color> winner() {
        return status() == GameStatus.CHECKMATE ? Optional.of(sideToMove.opposite()) : Optional.empty();
    }

    /** Number of leaf positions reachable in exactly {@code depth} plies; used to check move generation. */
    public long perft(int depth) {
        if (depth < 0) {
            throw new IllegalArgumentException("depth must not be negative");
        }
        if (depth == 0) {
            return 1;
        }
        List<Move> moves = legalMoves();
        if (depth == 1) {
            return moves.size();
        }
        long nodes = 0;
        for (Move move : moves) {
            play(move);
            nodes += perft(depth - 1);
            undo();
        }
        return nodes;
    }

    /** Placement and side to move; the remaining FEN fields are written as "no rights, no clocks". */
    public String toFen() {
        StringBuilder out = new StringBuilder();
        for (int rank = 7; rank >= 0; rank--) {
            int empty = 0;
            for (int file = 0; file < 8; file++) {
                Piece piece = board.at(file, rank);
                if (piece == null) {
                    empty++;
                    continue;
                }
                if (empty > 0) {
                    out.append(empty);
                    empty = 0;
                }
                out.append(piece.fen());
            }
            if (empty > 0) {
                out.append(empty);
            }
            if (rank > 0) {
                out.append('/');
            }
        }
        return out.append(sideToMove == Color.WHITE ? " w - - 0 1" : " b - - 0 1").toString();
    }
}
