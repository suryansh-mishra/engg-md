package lld.cases.chess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lld.cases.chess.IllegalMoveException.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ChessGameTest {
    static void playAll(ChessGame game, String moves) {
        for (String move : moves.trim().split("\\s+")) {
            game.play(Move.parse(move));
        }
    }

    private static Set<String> legal(ChessGame game) {
        return game.legalMoves().stream().map(Move::toString).collect(Collectors.toSet());
    }

    private static Set<String> legalFrom(ChessGame game, String square) {
        return game.legalMovesFrom(Square.of(square)).stream().map(Move::toString).collect(Collectors.toSet());
    }

    private static void assertRefused(ChessGame game, String move, Reason reason) {
        String before = game.toFen();
        int played = game.movesPlayed();
        IllegalMoveException refused = assertThrows(IllegalMoveException.class, () -> game.play(Move.parse(move)));
        assertEquals(reason, refused.reason(), move);
        assertEquals(before, game.toFen(), "a refused move must not change the board");
        assertEquals(played, game.movesPlayed());
    }

    @Test
    void theStartPositionHasTwentyLegalMovesAndRoundTripsThroughFen() {
        ChessGame game = ChessGame.newGame();

        assertEquals(20, game.legalMoves().size());
        assertEquals(Color.WHITE, game.sideToMove());
        assertEquals(GameStatus.ONGOING, game.status());
        assertEquals("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w - - 0 1", game.toFen());
        assertEquals(Optional.of(new Piece(Color.WHITE, PieceType.KING)), game.pieceAt(Square.of("e1")));
        assertEquals(Optional.empty(), game.pieceAt(Square.of("e4")));
    }

    @Test
    void foolsMateIsCheckmateAndBlackWins() {
        ChessGame game = ChessGame.newGame();

        playAll(game, "f2f3 e7e5 g2g4 d8h4");

        assertEquals(GameStatus.CHECKMATE, game.status());
        assertEquals(Optional.of(Color.BLACK), game.winner());
        assertEquals(List.of(), game.legalMoves());
        assertRefused(game, "a2a3", Reason.GAME_OVER);
    }

    @Test
    void scholarsMateNeedsTheBishopToProtectTheQueen() {
        ChessGame game = ChessGame.newGame();
        playAll(game, "e2e4 e7e5 f1c4 b8c6 d1h5 g8f6");

        assertEquals(GameStatus.ONGOING, game.status());
        game.play(Move.parse("h5f7"));

        assertEquals(GameStatus.CHECKMATE, game.status());
        assertEquals(Optional.of(Color.WHITE), game.winner());
    }

    @Test
    void theSameQueenMoveWithoutTheBishopIsOnlyCheckAndTheKingCapturesIt() {
        ChessGame game = ChessGame.newGame();
        playAll(game, "e2e4 e7e5 d1h5 b8c6 h5f7");

        assertEquals(GameStatus.CHECK, game.status());
        assertEquals(Set.of("e8f7"), legalFrom(game, "e8"));
        assertEquals(Optional.empty(), game.winner());
    }

    @Test
    void checkMustBeAnsweredAndOnlyTheAnswersAreLegal() {
        ChessGame game = ChessGame.fromFen("7k/8/8/8/8/8/4r3/R3K3 w - -");

        assertEquals(GameStatus.CHECK, game.status());
        assertEquals(Set.of("e1e2", "e1d1", "e1f1"), legal(game));
        assertRefused(game, "a1b1", Reason.KING_LEFT_IN_CHECK);
    }

    @Test
    void aKingCannotStepOntoAnAttackedSquare() {
        ChessGame game = ChessGame.fromFen("8/8/8/8/8/5k2/8/4K3 w - -");

        assertEquals(Set.of("e1d1", "e1d2", "e1f1"), legal(game));
        assertRefused(game, "e1e2", Reason.KING_LEFT_IN_CHECK);
    }

    @Test
    void aPinnedPieceCannotLeaveTheLineOfTheAttacker() {
        ChessGame game = ChessGame.fromFen("4k3/8/8/8/4r3/8/4N3/4K3 w - -");

        assertEquals(Set.of(), legalFrom(game, "e2"));
        assertRefused(game, "e2c3", Reason.KING_LEFT_IN_CHECK);
    }

    @Test
    void aPinnedRookMayStillMoveAlongThePin() {
        ChessGame game = ChessGame.fromFen("4k3/8/8/8/4r3/8/4R3/4K3 w - -");

        assertEquals(Set.of("e2e3", "e2e4"), legalFrom(game, "e2"));
    }

    @Test
    void stalemateIsADrawNotAWin() {
        ChessGame game = ChessGame.fromFen("7k/5Q2/6K1/8/8/8/8/8 b - -");

        assertEquals(GameStatus.STALEMATE, game.status());
        assertFalse(game.inCheck());
        assertEquals(Optional.empty(), game.winner());
        assertRefused(game, "h8g8", Reason.GAME_OVER);
    }

    @Test
    void promotingToAQueenCanDeliverMateAndUndoRestoresThePawn() {
        ChessGame game = ChessGame.fromFen("7k/5P2/6K1/8/8/8/8/8 w - -");
        String before = game.toFen();

        game.play(Move.parse("f7f8"));

        assertEquals(Optional.of(new Piece(Color.WHITE, PieceType.QUEEN)), game.pieceAt(Square.of("f8")));
        assertEquals(GameStatus.CHECKMATE, game.status());
        assertEquals(Move.parse("f7f8"), game.undo());
        assertEquals(before, game.toFen());
        assertEquals(Optional.of(new Piece(Color.WHITE, PieceType.PAWN)), game.pieceAt(Square.of("f7")));
    }

    @Test
    void undoRestoresCapturedPiecesTurnAndHistoryAllTheWayBack() {
        ChessGame game = ChessGame.newGame();
        String start = game.toFen();
        playAll(game, "e2e4 d7d5 e4d5 d8d5");
        String afterCaptures = game.toFen();
        assertEquals(Optional.of(new Piece(Color.BLACK, PieceType.QUEEN)), game.pieceAt(Square.of("d5")));

        game.undo();
        assertEquals(Optional.of(new Piece(Color.WHITE, PieceType.PAWN)), game.pieceAt(Square.of("d5")));
        assertEquals(Color.BLACK, game.sideToMove());
        game.play(Move.parse("d8d5"));
        assertEquals(afterCaptures, game.toFen());

        while (game.movesPlayed() > 0) {
            game.undo();
        }
        assertEquals(start, game.toFen());
        assertThrows(IllegalStateException.class, game::undo);
    }

    @Test
    void everyKindOfRefusalHasItsOwnReasonAndChangesNothing() {
        ChessGame game = ChessGame.newGame();

        assertRefused(game, "e4e5", Reason.EMPTY_SQUARE);
        assertRefused(game, "e7e5", Reason.NOT_YOUR_PIECE);
        assertRefused(game, "e2e5", Reason.ILLEGAL_GEOMETRY);
        assertRefused(game, "a1a3", Reason.ILLEGAL_GEOMETRY);
        assertRefused(game, "d1d2", Reason.ILLEGAL_GEOMETRY);
        assertRefused(game, "b1b3", Reason.ILLEGAL_GEOMETRY);
        assertRefused(game, "e2d3", Reason.ILLEGAL_GEOMETRY);
        assertEquals(20, game.legalMoves().size());
    }

    @Test
    void aPawnCapturesDiagonallyButNeverStraightAheadOntoAPiece() {
        ChessGame game = ChessGame.fromFen("4k3/8/8/3p4/4P3/8/8/4K3 w - -");

        assertEquals(Set.of("e4e5", "e4d5"), legalFrom(game, "e4"));
        ChessGame blocked = ChessGame.fromFen("4k3/8/8/4p3/4P3/8/8/4K3 w - -");
        assertEquals(Set.of(), legalFrom(blocked, "e4"));
    }

    @Test
    void generationNeverCapturesAKingEvenWhenOneIsAttacked() {
        Board board = new Board();
        board.put(Square.of("e1"), new Piece(Color.WHITE, PieceType.ROOK));
        board.put(Square.of("a1"), new Piece(Color.WHITE, PieceType.KING));
        board.put(Square.of("e8"), new Piece(Color.BLACK, PieceType.KING));
        board.put(Square.of("d7"), new Piece(Color.WHITE, PieceType.PAWN));
        board.put(Square.of("f6"), new Piece(Color.WHITE, PieceType.KNIGHT));

        List<Move> moves = MoveGenerator.pseudoLegal(board, Color.WHITE);

        assertTrue(moves.stream().noneMatch(move -> move.to().equals(Square.of("e8"))));
        assertTrue(moves.contains(Move.parse("e1e7")));
        assertTrue(MoveGenerator.isAttacked(board, Square.of("e8"), Color.WHITE));
    }

    @ParameterizedTest(name = "[{index}] rejects {0}")
    @CsvSource(delimiter = '|', value = {
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBN w|seven files in the last rank",
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP w|only seven ranks",
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR x|bad side",
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNX w|unknown piece letter",
        "rnbq1bnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w|no black king",
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKKNR w|two white kings",
        "Pnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w|pawn on the last rank",
        "4k3/8/8/8/8/8/8/4RK2 w|black king in check with white to move",
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR|missing side"
    })
    void fromFenRejectsPositionsThatCannotOccur(String fen, String why) {
        assertThrows(IllegalArgumentException.class, () -> ChessGame.fromFen(fen), why);
    }

    @ParameterizedTest
    @ValueSource(strings = {"e2", "e2e", "e2e9", "i2i3", "", "e2e4e5"})
    void moveParsingRejectsMalformedCoordinates(String text) {
        assertThrows(IllegalArgumentException.class, () -> Move.parse(text));
    }

    @Test
    void knownLimitationCastlingIsNotGenerated() {
        ChessGame game = ChessGame.fromFen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1");

        assertEquals(Set.of("e1d1", "e1d2", "e1e2", "e1f2", "e1f1"), legalFrom(game, "e1"));
    }

    @Test
    void knownLimitationEnPassantIsNotGenerated() {
        ChessGame game = ChessGame.fromFen("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1");

        assertEquals(Set.of("e5e6"), legalFrom(game, "e5"));
    }

    @Test
    void knownLimitationOnlyQueenPromotionExists() {
        ChessGame game = ChessGame.fromFen("8/P6k/8/8/8/8/8/K7 w - -");

        assertEquals(Set.of("a7a8"), legalFrom(game, "a7"));
        game.play(Move.parse("a7a8"));
        assertEquals(Optional.of(new Piece(Color.WHITE, PieceType.QUEEN)), game.pieceAt(Square.of("a8")));
    }

    @Test
    void statusIsRecomputedFromThePositionSoUndoOfAMateRestoresPlay() {
        ChessGame game = ChessGame.newGame();
        playAll(game, "f2f3 e7e5 g2g4 d8h4");
        assertEquals(GameStatus.CHECKMATE, game.status());

        game.undo();

        assertEquals(GameStatus.ONGOING, game.status());
        assertTrue(game.legalMoves().contains(Move.parse("d8h4")));
        List<String> all = new ArrayList<>(legal(game));
        assertEquals(game.legalMoves().size(), all.size());
    }
}
