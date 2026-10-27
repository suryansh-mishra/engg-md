package lld.cases.chess;

/**
 * The warm-up: a 3x3 board game with the same shape as chess (turns, rejected illegal moves, a
 * terminal status), small enough to see whole. Not thread-safe.
 */
public final class TicTacToe {
    public enum Mark {
        X,
        O
    }

    public enum Status {
        IN_PROGRESS,
        X_WINS,
        O_WINS,
        DRAW
    }

    private static final int[][] LINES = {
        {0, 1, 2}, {3, 4, 5}, {6, 7, 8}, {0, 3, 6}, {1, 4, 7}, {2, 5, 8}, {0, 4, 8}, {2, 4, 6}
    };

    private final Mark[] cells = new Mark[9];
    private Mark next = Mark.X;
    private int played;

    public Mark nextMark() {
        return next;
    }

    /** Places the next mark at row/column 0..2; throws {@link IllegalArgumentException} or {@link IllegalStateException} and changes nothing. */
    public Status play(int row, int column) {
        if (status() != Status.IN_PROGRESS) {
            throw new IllegalStateException("game is over: " + status());
        }
        if (row < 0 || row > 2 || column < 0 || column > 2) {
            throw new IllegalArgumentException("off the board: " + row + "," + column);
        }
        int cell = row * 3 + column;
        if (cells[cell] != null) {
            throw new IllegalArgumentException("cell taken: " + row + "," + column);
        }
        cells[cell] = next;
        next = next == Mark.X ? Mark.O : Mark.X;
        played++;
        return status();
    }

    public Status status() {
        for (int[] line : LINES) {
            Mark first = cells[line[0]];
            if (first != null && first == cells[line[1]] && first == cells[line[2]]) {
                return first == Mark.X ? Status.X_WINS : Status.O_WINS;
            }
        }
        return played == cells.length ? Status.DRAW : Status.IN_PROGRESS;
    }

    public Mark markAt(int row, int column) {
        return cells[row * 3 + column];
    }

    @Override
    public String toString() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            out.append(cells[i] == null ? "." : cells[i].name());
            if (i % 3 == 2 && i < 8) {
                out.append('/');
            }
        }
        return out.toString();
    }
}
