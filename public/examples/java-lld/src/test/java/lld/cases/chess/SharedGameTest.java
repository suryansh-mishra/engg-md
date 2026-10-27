package lld.cases.chess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class SharedGameTest {
    private static <T> List<T> runTogether(ExecutorService pool, List<Callable<T>> jobs) throws Exception {
        CyclicBarrier gate = new CyclicBarrier(jobs.size());
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> job : jobs) {
            futures.add(pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return job.call();
            }));
        }
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        return results;
    }

    @RepeatedTest(50)
    void twoThreadsPlayingTheSameOpeningMoveGiveExactlyOneSuccess() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 200; round++) {
                SharedGame game = new SharedGame(ChessGame.newGame());
                AtomicInteger refused = new AtomicInteger();
                List<Callable<Integer>> jobs = new ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    jobs.add(() -> {
                        try {
                            return game.play(Move.parse("e2e4"));
                        } catch (IllegalMoveException expected) {
                            refused.incrementAndGet();
                            return -1;
                        }
                    });
                }

                List<Integer> results = runTogether(pool, jobs);

                assertEquals(1, results.stream().filter(n -> n == 1).count(), "round " + round);
                assertEquals(1, refused.get());
                assertEquals(List.of(Move.parse("e2e4")), game.history());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void fourThreadsPlayingRandomLegalMovesLeaveAReplayableGame() throws Exception {
        long seed = 20261025L;
        SharedGame game = new SharedGame(ChessGame.newGame());
        AtomicInteger played = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Void>> jobs = new ArrayList<>();
            for (int worker = 0; worker < 4; worker++) {
                Random random = new Random(seed + worker);
                jobs.add(() -> {
                    for (int attempt = 0; attempt < 300; attempt++) {
                        List<Move> moves = game.legalMoves();
                        if (moves.isEmpty()) {
                            return null;
                        }
                        try {
                            game.play(moves.get(random.nextInt(moves.size())));
                            played.incrementAndGet();
                        } catch (IllegalMoveException stale) {
                            // another thread moved between the read and the play: a normal outcome
                        }
                    }
                    return null;
                });
            }

            runTogether(pool, jobs);
        } finally {
            pool.shutdownNow();
        }

        assertTrue(played.get() > 0);
        assertEquals(played.get(), game.history().size());
        ChessGame replay = ChessGame.newGame();
        for (Move move : game.history()) {
            replay.play(move);
        }
        assertEquals(game.toFen(), replay.toFen());
    }

    @Test
    void aMoveChosenFromAStaleLegalMoveListIsRefusedNotApplied() {
        SharedGame game = new SharedGame(ChessGame.newGame());
        List<Move> staleChoices = game.legalMoves();
        Move stale = Move.parse("e2e3");
        assertTrue(staleChoices.contains(stale));
        game.play(Move.parse("e2e4"));
        String fenBefore = game.toFen();

        IllegalMoveException refused = assertThrows(IllegalMoveException.class, () -> game.play(stale));

        assertEquals(IllegalMoveException.Reason.EMPTY_SQUARE, refused.reason());
        assertEquals(fenBefore, game.toFen());
        assertEquals(1, game.history().size());
    }

    @Test
    void undoOnASharedGameRemovesTheMoveFromHistoryToo() {
        SharedGame game = new SharedGame(ChessGame.newGame());
        game.play(Move.parse("e2e4"));

        assertEquals(Move.parse("e2e4"), game.undo());

        assertEquals(List.of(), game.history());
        assertThrows(IllegalStateException.class, game::undo);
    }
}
