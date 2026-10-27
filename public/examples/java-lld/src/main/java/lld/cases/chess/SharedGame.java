package lld.cases.chess;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A {@link ChessGame} shared between threads (for example two players' request handlers). One lock
 * guards every read and write of the game, so each method is atomic. A caller that reads
 * {@link #legalMoves()} and then calls {@link #play} is still checking and then acting: another
 * thread may move in between, and the play is then refused with {@link IllegalMoveException}
 * rather than corrupting the game. Callers must treat that refusal as a normal outcome.
 */
public final class SharedGame {
    private final ReentrantLock lock = new ReentrantLock();
    private final ChessGame game;
    private final List<Move> played = new ArrayList<>();

    public SharedGame(ChessGame game) {
        this.game = game;
    }

    /** Plays the move and returns the number of moves played so far (1 for the first). */
    public int play(Move move) {
        lock.lock();
        try {
            game.play(move);
            played.add(move);
            return played.size();
        } finally {
            lock.unlock();
        }
    }

    public Move undo() {
        lock.lock();
        try {
            Move undone = game.undo();
            played.remove(played.size() - 1);
            return undone;
        } finally {
            lock.unlock();
        }
    }

    public List<Move> legalMoves() {
        lock.lock();
        try {
            return game.legalMoves();
        } finally {
            lock.unlock();
        }
    }

    public GameStatus status() {
        lock.lock();
        try {
            return game.status();
        } finally {
            lock.unlock();
        }
    }

    /** Moves played so far, oldest first, as an immutable copy. */
    public List<Move> history() {
        lock.lock();
        try {
            return List.copyOf(played);
        } finally {
            lock.unlock();
        }
    }

    public String toFen() {
        lock.lock();
        try {
            return game.toFen();
        } finally {
            lock.unlock();
        }
    }
}
