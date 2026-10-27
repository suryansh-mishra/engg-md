package lld.cases.chess;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Move-generation oracle: leaf-position counts for fixed positions, from the Chess Programming Wiki
 * "Perft Results" page. Only depths where the reference counts contain no castling, en passant or
 * underpromotion are used, because those rules are not implemented.
 */
@Timeout(60)
class ChessPerftTest {
    private record Counts(long nodes, long captures, long checks, long mates) {
    }

    private static Counts count(ChessGame game, int depth) {
        long[] totals = new long[4];
        walk(game, depth, totals);
        return new Counts(totals[0], totals[1], totals[2], totals[3]);
    }

    private static void walk(ChessGame game, int depth, long[] totals) {
        for (Move move : game.legalMoves()) {
            boolean capture = game.pieceAt(move.to()).isPresent();
            game.play(move);
            if (depth == 1) {
                totals[0]++;
                if (capture) {
                    totals[1]++;
                }
                GameStatus status = game.status();
                if (status == GameStatus.CHECK || status == GameStatus.CHECKMATE) {
                    totals[2]++;
                }
                if (status == GameStatus.CHECKMATE) {
                    totals[3]++;
                }
            } else {
                walk(game, depth - 1, totals);
            }
            game.undo();
        }
    }

    @Test
    void startPositionNodeCountsMatchTheReferenceToDepthFour() {
        ChessGame game = ChessGame.newGame();
        String start = game.toFen();

        assertEquals(20, game.perft(1));
        assertEquals(400, game.perft(2));
        assertEquals(8_902, game.perft(3));
        assertEquals(197_281, game.perft(4));
        assertEquals(start, game.toFen(), "perft must leave the game exactly as it found it");
    }

    @Test
    void startPositionCapturesChecksAndMatesMatchTheReference() {
        assertEquals(new Counts(8_902, 34, 12, 0), count(ChessGame.newGame(), 3));
        assertEquals(new Counts(197_281, 1_576, 469, 8), count(ChessGame.newGame(), 4));
    }

    @Test
    void rookEndgamePositionMatchesTheReferenceToDepthTwo() {
        String fen = "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1";

        assertEquals(new Counts(14, 1, 2, 0), count(ChessGame.fromFen(fen), 1));
        assertEquals(new Counts(191, 14, 10, 0), count(ChessGame.fromFen(fen), 2));
    }
}
