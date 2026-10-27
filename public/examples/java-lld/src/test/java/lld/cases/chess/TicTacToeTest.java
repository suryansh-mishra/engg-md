package lld.cases.chess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import lld.cases.chess.TicTacToe.Mark;
import lld.cases.chess.TicTacToe.Status;
import org.junit.jupiter.api.Test;

class TicTacToeTest {
    private static Status playAll(TicTacToe game, int... cells) {
        Status status = game.status();
        for (int cell : cells) {
            status = game.play(cell / 3, cell % 3);
        }
        return status;
    }

    @Test
    void xWinsOnARowAndTheGameIsThenOver() {
        TicTacToe game = new TicTacToe();

        assertEquals(Status.X_WINS, playAll(game, 0, 3, 1, 4, 2));

        assertEquals(Status.X_WINS, game.status());
        assertThrows(IllegalStateException.class, () -> game.play(2, 2));
    }

    @Test
    void oWinsOnADiagonal() {
        assertEquals(Status.O_WINS, playAll(new TicTacToe(), 1, 0, 3, 4, 5, 8));
    }

    @Test
    void aFullBoardWithoutALineIsADraw() {
        TicTacToe game = new TicTacToe();

        assertEquals(Status.DRAW, playAll(game, 0, 1, 2, 4, 3, 5, 7, 6, 8));
        assertEquals("XOX/XOO/OXX", game.toString());
    }

    @Test
    void aRefusedMoveChangesNothingAndTurnsAlternate() {
        TicTacToe game = new TicTacToe();
        game.play(1, 1);

        assertThrows(IllegalArgumentException.class, () -> game.play(1, 1));
        assertThrows(IllegalArgumentException.class, () -> game.play(3, 0));
        assertEquals(Mark.O, game.nextMark());
        assertEquals(Mark.X, game.markAt(1, 1));
        assertEquals(".../.X./...", game.toString());
    }
}
