---
title: "Case: chess and board games"
subtitle: "Legality is a filter, not a generator: pseudo-legal moves, make, test your own king, unmake. Check, checkmate, stalemate and undo fall out, and what is not built is said out loud."
description: "Build tic-tac-toe and then a bounded chess engine of rules in Java 21: pseudo-legal generation that never captures a king, legality by apply-test-revert, derived check, checkmate and stalemate, undo, a perft oracle, and a game shared under one lock, with castling and en passant as stated extensions."
readingTime: "30 min"
---

Board games are the cleanest place to practise a rule that matters everywhere in object design: *a move is only valid if the resulting state is valid*. The studio starts with tic-tac-toe, where that rule is nearly invisible, and then builds the rules of chess, where it is the whole problem. A knight is not allowed to move if it exposes its own king, and nothing in the knight's own movement pattern knows that.

The scope is stated bluntly because chess is a rabbit hole. Implemented: piece movement and blocking, captures, turn order, check, checkmate, stalemate, undo, and promotion to a queen. Not implemented: castling, en passant, underpromotion, draws by repetition, the fifty-move rule, insufficient material, clocks and any engine or AI. Those are the stated extensions in S7, and the code, its documentation and its tests all say so. The package is `lld.cases.chess`, independent of the other studios, and the modelling vocabulary comes from [invariants and illegal states](/java-lld/invariants-and-illegal-states/) and [state machines and legal transitions](/java-lld/state-machines-and-legal-transitions/).

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/case-chess-and-board-games.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/case-chess-and-board-games.svg" width="960" height="540" loading="lazy" alt="The move pipeline: pseudo-legal generation, apply, test whether the mover's own king is attacked, revert. A table deriving ONGOING, CHECK, CHECKMATE and STALEMATE from legal move count and check, the refusal order, a small board with a bishop pinning a knight to its king, and published perft counts used as an oracle." /></a>
  <figcaption>Figure 1. One loop answers three questions: which moves are legal, whether a proposed move is legal, and whether the side to move has any move at all.</figcaption>
</figure>

## S0. Clarify and scope

**Requirements (six).**

1. A game starts from the standard position, or from a position given as the placement and side-to-move fields of a FEN string, validated.
2. Two sides alternate. A move is a source and a destination square. A move for the wrong side, from an empty square, or against the piece's geometry is refused with a specific reason.
3. A move that leaves the mover's own king attacked is refused, including a move by a pinned piece.
4. After each move the game reports ONGOING, CHECK, CHECKMATE or STALEMATE. A winner exists only after checkmate.
5. `undo` takes back the last move exactly, including captured pieces and promotions.
6. A game can be shared by threads without corrupting it.

**Non-goals.** Engine, AI or evaluation; clocks; PGN and opening books; the draw rules listed above. Castling, en passant and underpromotion are *rules of chess that are deliberately absent*, not non-goals in spirit, and S7 specifies what each would change.

**Assumptions.** Squares are file and rank indices; coordinate notation like `e2e4` is accepted. Promotion always produces a queen. The side to move in a loaded position must not leave the opponent already in check.

## S1. Model

| Concept | Kind | Owner | Notes |
| --- | --- | --- | --- |
| `Color`, `Square`, `Move` | values | none | `Move(from, to)` parses `e2e4`; there is no promotion field, because promotion is queen-only. |
| `PieceType` | enum with data | none | Letter, whether it slides, and its direction vectors; the pawn alone is special-cased. |
| `Piece` | value (record) | none | Color and type. |
| `Board` | mutable grid | one `ChessGame` | A flat array of 64 squares; only `ChessGame` and the generator touch it. |
| `MoveGenerator` | stateless functions | none | `pseudoLegal` and `isAttacked`. |
| `ChessGame` | aggregate root | itself | Board, side to move, history of `UndoRecord`s. |
| `GameStatus` | enum | none | ONGOING, CHECK, CHECKMATE, STALEMATE. |
| `IllegalMoveException` | exception with a reason | none | Five reasons, in a fixed order. |
| `SharedGame` | thread-safe wrapper | itself | One lock and its own history list. |
| `TicTacToe` | warm-up game | itself | Same shape, three by three. |

**Why not a class per piece?** The movement of every piece except the pawn is data: a list of direction vectors and whether the piece repeats the step. `PieceType` carries exactly that, so adding a fairy piece is one enum constant, and the generator has one loop for all of them. A subclass per piece with a polymorphic `moves()` would spread the same rule over six files and still need the board to answer "is this square attacked". The honest cost of the data-driven choice is the pawn: it moves forward but captures sideways, so it is a `switch` branch in the generator. Prompt 1 asks you to weigh this.

**The warm-up.** `TicTacToe` has the same shape as chess in miniature: a turn, a refusal that changes nothing, and a terminal status. Its whole win rule is a table of the eight lines:

```java
    public Status status() {
        for (int[] line : LINES) {
            Mark first = cells[line[0]];
            if (first != null && first == cells[line[1]] && first == cells[line[2]]) {
                return first == Mark.X ? Status.X_WINS : Status.O_WINS;
            }
        }
        return played == cells.length ? Status.DRAW : Status.IN_PROGRESS;
    }
```

Status is *derived* from the board, never stored. That choice scales: in chess the status is also computed from the position, which is why undoing a checkmating move needs no special case.

## S2. API and contract

| Method | Result | Notes |
| --- | --- | --- |
| `newGame()`, `fromFen(text)` | a game | Validates; throws `IllegalArgumentException` on an impossible position. |
| `legalMoves()`, `legalMovesFrom(square)` | list of `Move` | Fully legal, not pseudo-legal. |
| `play(move)` | void | Throws `IllegalMoveException` with a reason and changes nothing. |
| `undo()` | the undone `Move` | `IllegalStateException` if there is nothing to undo. |
| `status()`, `winner()`, `inCheck()` | derived values | Recomputed from the position on each call. |
| `sideToMove()`, `pieceAt(square)`, `toFen()`, `perft(depth)` | queries | Reading and testing aids. |

The class has more than eight public methods; it is a rules engine whose query surface is wide and whose commands are exactly two: `play` and `undo`. The studio notes this as a deliberate widening of the usual API budget.

**Thread-safety statement.** `ChessGame` itself has *none*: it is a single-writer object. `SharedGame` wraps one game with one `ReentrantLock`, so each of its methods is atomic.[^lock] The class documentation states the limit that no lock can remove: a caller that reads `legalMoves()` and then calls `play(...)` is checking and then acting, so another thread may move in between, and the play is then *refused* rather than applied wrongly. A refusal is an ordinary outcome that callers must handle.

## S3. State and invariants

| # | Invariant | Enforced by |
| --- | --- | --- |
| C1 | Exactly one king per side | `fromFen` validation; no move can capture a king, and pieces are only moved, captured (never kings) or promoted |
| C2 | The side that just moved never leaves its own king attacked | `leavesKingSafe` is checked in `legalMoves` and in `play` |
| C3 | Sides alternate | `play` flips `sideToMove`; `undo` flips it back |
| C4 | A refused move changes nothing | every refusal throws before `apply`; a test compares the FEN and move count before and after |
| C5 | A king is never captured | `capturable` excludes kings from generation |
| C6 | After the game ends no move is accepted | `play` checks `hasLegalMove` first and refuses with `GAME_OVER` |
| C7 | `undo` restores board, side to move and history exactly | `UndoRecord(move, moved, captured)`; a test undoes a whole game and compares FENs |
| C8 | A loaded position is one that could occur | pawn on first or last rank, wrong king count, bad ranks and letters, and the side not to move being in check are all rejected |

The FIDE Laws state the same core rules: a king is in check when attacked, even by a piece that is itself pinned; no piece may be moved so as to expose or leave the own king in check; and capturing the opponent's king is not allowed.[^fide] C2 and C5 are those sentences made executable.

The order of refusal in `play` is part of the contract and is documented in the figure: `GAME_OVER`, then `EMPTY_SQUARE`, then `NOT_YOUR_PIECE`, then `ILLEGAL_GEOMETRY`, then `KING_LEFT_IN_CHECK`. A caller can therefore tell "you tried to move a piece that is not there" from "that piece cannot move like that" from "that move would expose your king".

## S4. Core mechanism

### Generation produces pseudo-legal moves

*Pseudo-legal* means the geometry and blocking are right, but the mover's own king may be left attacked. The generator walks the board, and for each piece of the side to move emits moves using the piece's vectors, stopping at blockers. A capture of an enemy piece is allowed, with one exception that carries a lot of weight:

```java
    /** An enemy piece other than a king: generation never produces a king capture. */
    private static boolean capturable(Piece target, Color mover) {
        return target != null && target.color() != mover && target.type() != PieceType.KING;
    }
```

Generation never produces a king capture. A king that is under attack is *detected* by a separate function, `isAttacked`, which asks "does any piece of colour X attack this square?" by looking outward from the square: for pawns, knights and the adjacent king squares it checks fixed offsets, and for sliders it walks the rays until the first piece. Attack detection does not depend on whether the attacker could legally move, which is exactly the FIDE wording that a pinned piece still gives check.

The design reason: if the generator could emit "capture the king", the rest of the code would need a branch for it and a way to avoid executing it, and a single missed branch would delete a king and corrupt the board. Making the capture *unrepresentable in generation* removes that class of bug. A test builds a position where a king is attacked and asserts both that no generated move lands on it and that `isAttacked` reports the attack.

### Legality is apply, test, revert

```java
    /** Make the move, ask whether the mover's king is attacked, unmake. */
    private boolean leavesKingSafe(Move move) {
        Color mover = sideToMove;
        UndoRecord record = apply(move);
        boolean safe = !MoveGenerator.isAttacked(board, board.kingSquare(mover), mover.opposite());
        revert(record);
        return safe;
    }
```

This one loop is the center of the studio. Pins, discovered attacks, a king stepping onto an attacked square, and the need to answer a check all reduce to the same question asked after a *trial* move. No special pin logic exists. A pinned piece's moves are generated (it is a knight with jumps) and every one fails the test because the king is then attacked.

`apply` records what it needs to undo the move: the mover as it was before (so an undone promotion gives back a pawn) and the captured piece (or null). `revert` puts both back.

```java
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
```

### Status is derived

```java
    public GameStatus status() {
        boolean check = inCheck();
        boolean canMove = hasLegalMove();
        if (canMove) {
            return check ? GameStatus.CHECK : GameStatus.ONGOING;
        }
        return check ? GameStatus.CHECKMATE : GameStatus.STALEMATE;
    }
```

The two facts that matter are whether the side to move is in check and whether it has any legal move. With a legal move it is CHECK or ONGOING. With none, it is CHECKMATE if in check and STALEMATE otherwise, which the Laws treat as a draw.[^fide] Nothing about the status is stored, so after `undo` of a checkmating move the game is ONGOING again without any repair code, and a test undoes Fool's Mate to prove it.

### Why make and unmake, not copy the board

An alternative is to copy the whole board for every trial move. It is simpler to reason about and wasteful: a depth-4 walk from the start position visits 197,281 leaf positions, and each internal step would allocate a board. The approach here mutates one board and restores it, which is only safe because `revert` is the exact inverse of `apply` and the undo record holds everything needed. The cost is that the inverse must be correct, which is why the perft test below exists.

## S5. Concurrency and failure

Chess has almost no concurrency of its own: a game has two players alternating. The concurrency appears only when a *server* lets two request handlers touch one game, so the stance is precise: `ChessGame` is single-writer, and `SharedGame` adds one lock.

```java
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
```

One lock guards every read and write, including the wrapper's own history list. A `ReentrantLock` has the same basic semantics as the implicit monitor lock, with extended capabilities, and the `try`/`finally` idiom is the way to guarantee release.[^lock] Because `ChessGame.play` throws before it changes anything, a refused move leaves the lock released and the game intact, and `played` is only appended *after* the game accepted the move, so the wrapper's history and the game cannot disagree.

| Step | Thread A | Thread B | Result |
| --- | --- | --- | --- |
| 1 | `legalMoves()` returns a list containing `e2e3` | | A holds a stale list later |
| 2 | | `play(e2e4)` | accepted, black to move, e2 empty |
| 3 | `play(e2e3)` from A's list | | refused with `EMPTY_SQUARE`; board and history unchanged |

That table is the deterministic test `aMoveChosenFromAStaleLegalMoveListIsRefusedNotApplied`. Two more tests use real threads, released together by a `CyclicBarrier`.[^barrier] In the first, 200 rounds of two threads play the same opening move: exactly one succeeds every round and the other is refused, and the history holds one move. In the second, four threads each attempt up to 300 random legal moves, treating a refusal as normal; afterwards the number of successes equals the history length, and replaying the history in a fresh game yields the same FEN as the shared game. The replay is the strong assertion: it shows the history is a *valid* game, not merely a list of the right length.

**Failure behaviour.** A bad move throws `IllegalMoveException` and changes nothing; the board, the side to move and the history are asserted equal before and after for each of the five reasons. A malformed FEN or coordinate throws `IllegalArgumentException`. There is no I/O and no clock, so there is no unknown-outcome case in this studio.

## S6. Tests

| Class | Tests | Covers |
| --- | --- | --- |
| `ChessGameTest` | 33 | start position (20 moves, FEN round trip), Fool's Mate and Scholar's Mate, the same queen move without protection only giving check, answering check, king onto an attacked square, pinned knight and pinned rook, stalemate, promotion mate with undo, full-game undo, the five refusal reasons, pawn captures, no king capture, nine bad FENs (parameterized), malformed coordinates, three known-limitation tests, undo of a mate |
| `ChessPerftTest` | 3 | node counts to depth 4, captures, checks and mates, a rook endgame |
| `SharedGameTest` | 4 | the three races and undo through the wrapper |
| `TicTacToeTest` | 4 | row win and game over, diagonal win, draw, refused move |

Two example tests show how a rule becomes an assertion. The pin test:

```java
    @Test
    void aPinnedPieceCannotLeaveTheLineOfTheAttacker() {
        ChessGame game = ChessGame.fromFen("4k3/8/8/8/4r3/8/4N3/4K3 w - -");

        assertEquals(Set.of(), legalFrom(game, "e2"));
        assertRefused(game, "e2c3", Reason.KING_LEFT_IN_CHECK);
    }
```

The white knight on e2 is pinned to the king on e1 by a black rook on e4. The knight has pseudo-legal jumps, none of them legal. The companion test checks that a pinned *rook* on the same file may still move along the pin to e3 or e4. Figure 1 shows the same idea on a diagonal with a bishop, which is a different position from this test.

The oracle test compares the engine against published numbers:

```java
        assertEquals(20, game.perft(1));
        assertEquals(400, game.perft(2));
        assertEquals(8_902, game.perft(3));
        assertEquals(197_281, game.perft(4));
```

A *perft* count is the number of legal move paths of a given length from a position. The Chess Programming Wiki lists reference values: 20 and 400 for depths one and two from the initial position, and larger counts for deeper levels, along with breakdowns of captures, checks and checkmates.[^perft] The tests also compare 34 captures, 12 checks and 0 mates at depth 3 (8,902 nodes), and 1,576 captures, 469 checks and 8 checkmates at depth 4. A move generator with a subtle bug in pins, blocking, or undo almost always disagrees with these numbers, which makes them a far stronger check than hand-written examples.

**What the oracle does *not* cover.** Perft values at deeper levels include castling, en passant and promotions, which this engine does not implement, so only depths where the published counts contain none of them are used: the initial position to depth 4, and one rook-endgame position to depth 2 (14 and 191 nodes). The tests say so in a comment, and three tests named `knownLimitation...` pin the behaviour: castling squares are not generated, an en passant capture is not generated, and only queen promotion exists. A "known limitation" test is a statement that the gap is intentional and visible, and it will fail loudly when someone implements the rule and forgets to update the claim.

**Evidence from the run that produced this lesson.** JDK 21.0.13, JUnit 6.1.3, from `public/examples/java-lld`:

```bash
mvn -Dtest='lld.cases.chess.*Test' test
```

Result: 142 test executions from 44 methods, 0 failures, 0 errors, 0 skipped. The two thread-based `SharedGameTest` methods (the same-move race and the four-thread random play) run 50 times each; the other two methods in that class are single-threaded and run once. The slowest class is `SharedGameTest` at under half a second. No repetition failed, which shows no flake in 50 tries and is not a proof.

## S7. Extensions and what they break

These are the three rules the lesson promised to specify. None of them is implemented, and each one changes the model in a specific place.

1. **Castling.** It needs *state the position does not currently carry*: each side's castling rights, which are lost when a king or rook moves for the first time. The `Move` type also needs to express a two-piece move, `UndoRecord` must restore both pieces and the rights, and legality gains an extra rule (the king may not castle out of, through, or into check), which `isAttacked` already answers. The FEN parser already accepts the rights field and ignores it; it would start reading it. Perft counts at deeper levels would then include castling and become usable.
2. **En passant.** It also needs state: the square a pawn just skipped over, valid for exactly one reply. The captured pawn is *not* on the destination square, so `apply` must remove a piece from another square and `UndoRecord` must remember it. Without it the engine can misreport CHECKMATE where an en passant capture is the only escape from check, which the class documentation states.
3. **Underpromotion.** `Move` gains a promotion piece, the generator emits four moves for each promoting pawn push or capture, and the status derivation is unchanged. The current queen-only rule is stated in the `Move` documentation.

Order of work if you extend: add the state, make `apply` and `revert` exact inverses for it, add a known-limitation test's *opposite* (a test that now passes), and then raise the perft oracle's depth.

## S8. Production boundary

A real service would persist the game as the move list (the history is already a replayable value, which the shared-game test checks), send each player's move with a request id so a retry does not play twice, and store the game with a version so two servers cannot both accept a move. See [idempotent commands and request ids](/java-lld/idempotent-commands-and-request-ids/) and [in-process atomicity versus database transactions](/java-lld/in-process-atomicity-versus-database-transactions/). Real-time play adds clocks, which are a separate state machine and a [clock dependency](/java-lld/clocks-as-dependencies-and-monotonic-time/), and a lobby that matches players is a design of its own. An engine that searches deeply would be a separate component that treats this rules engine as a move-generation oracle.

## Trade-off prompts

Decide your answer first; the hidden answers are in the check block below.

1. **A class per piece or a sealed type with a `switch`?** Compare these with the data-driven enum used here.
2. **Copy the board or make and unmake?** What must be true for make and unmake to be safe?
3. **Where does check detection live?** Weigh the generator, the board and the game object.
4. **A king capture is simply never generated.** What would you lose by allowing it and detecting check as "a king can be captured next move"?

| Decision | Chosen here | Alternative | What the alternative costs |
| --- | --- | --- | --- |
| Piece behaviour | Data (vectors) with a pawn branch | Class per piece | Rules spread over files; nothing is simpler for sliders |
| Trial moves | Make, test, unmake | Copy the board | Allocation per candidate; much simpler reasoning |
| Check detection | `isAttacked`, separate from generation | Derive from generated moves | Needs king captures to be generatable |
| Status | Derived on demand | Stored field updated by `play` | Must be repaired by `undo`; can go stale |
| Sharing | One lock around a single-writer game | Make the game itself concurrent | Fine-grained locking for no benefit with two players |

## Exercise: rerun it from a blank file in 45 minutes

Start with an empty package and no copy of this code. Time-box: 45 minutes. Build tic-tac-toe first, then the chess rules. You are done when your tests satisfy every criterion.

**Acceptance criteria.**

1. Six requirements and at least three non-goals, and a written list of the chess rules you are *not* implementing.
2. A data-driven piece type, a pseudo-legal generator that cannot emit a king capture, and a separate attack test.
3. Legality by apply, test, revert, with an undo record that restores a promoted pawn.
4. `status()` derived from legal-move count and check, with tests for check, Fool's Mate (checkmate), a stalemate position, and the undo of a mate returning to ONGOING.
5. Tests for a pinned piece, a king stepping onto an attacked square, and answering a check, each asserting a specific refusal reason and that the board is unchanged.
6. A perft test: 20, 400 and 8,902 from the start position, which must pass before any other feature is added.
7. A shared wrapper with one lock and a deterministic stale-move test, plus a threaded race where exactly one of two identical moves succeeds.
8. Three tests whose names say *known limitation*, pinning castling, en passant and underpromotion as absent.

<details class="knowledge-check">
<summary>Answers to the four trade-off prompts, and a self-check for the rerun</summary>

**1. Class per piece, sealed type with `switch`, or data.** A class per piece reads well but spreads one question ("where can this move?") over six files, and bishops, rooks and queens would share most of their code anyway. A sealed type with a `switch` keeps the rules in one place and gets compiler-checked exhaustiveness, which is a good choice when the behaviours really differ. Here five of six pieces differ only by direction vectors and a repeat flag, so data is the smallest model and extends to new pieces with one constant. The pawn does not fit the data (forward moves, sideways captures, two-step first move) and is a branch. Choose classes or a sealed type when pieces carry behaviour or state the data cannot express.

**2. Copy or make and unmake.** Copying makes every trial independent and is hard to get wrong, but it allocates a board per candidate move, which matters for perft and engines. Make and unmake is cheap and allocation-free, and is safe only if three things hold: `revert` is the exact inverse of `apply`, the undo record captures everything `apply` destroyed (the moved piece as it was, and the captured piece), and no code runs between `apply` and `revert` that can throw and skip it. The perft test is the proof that the inverse is right, which is why it is the first check to keep green.

**3. Where check detection lives.** In the generator it would mix attack questions into move production and tempt the code to use generated moves to detect check, which needs king captures. On the board it would give the board knowledge of piece rules, which it should not have. A stateless function that takes a board, a square and a colour keeps one definition of "attacked" that both the legality filter and the status use. The game object decides what to do with the answer.

**4. Allowing the king capture.** You would then have to guarantee it is never *executed*, with a branch in every code path that applies a move, and one missed branch silently removes a king and corrupts the invariant that each side has one. Because legality already forbids leaving a king attacked, a position where a king could be captured can only arise from a bug, and generation that cannot express it turns that bug into a failing test rather than a corrupted board. FIDE also states that capturing the king is not allowed.

**Self-check for the rerun.** Your solution should satisfy these: the generator cannot emit a king capture; attack detection is independent of generation; legality uses apply, test and revert; the status is derived and never stored; every refusal leaves the board, the side to move and the history unchanged; perft passes to depth three or four; `undo` restores a promoted pawn; the shared wrapper appends to its history only after the game accepted the move; and three tests state which chess rules are missing.

</details>

**Takeaway:** a rules engine is small when legality is one filter, "after this move, is my own king attacked?", applied to cheap pseudo-legal candidates. Derive status instead of storing it, make illegal captures unrepresentable, check the whole thing against a published oracle, and say plainly which rules are not built.

Source: [`ChessGame.java`](/examples/java-lld/src/main/java/lld/cases/chess/ChessGame.java), [`MoveGenerator.java`](/examples/java-lld/src/main/java/lld/cases/chess/MoveGenerator.java), [`SharedGame.java`](/examples/java-lld/src/main/java/lld/cases/chess/SharedGame.java), [`TicTacToe.java`](/examples/java-lld/src/main/java/lld/cases/chess/TicTacToe.java), [`ChessGameTest.java`](/examples/java-lld/src/test/java/lld/cases/chess/ChessGameTest.java), [`ChessPerftTest.java`](/examples/java-lld/src/test/java/lld/cases/chess/ChessPerftTest.java), [`SharedGameTest.java`](/examples/java-lld/src/test/java/lld/cases/chess/SharedGameTest.java). Run `mvn -Dtest='lld.cases.chess.*Test' test` from `public/examples/java-lld`. This closes the first set of case studios; the next set begins with [a rate limiter](/java-lld/case-rate-limiter/).

## References

[^lock]: Oracle, [`java.util.concurrent.locks.ReentrantLock`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/locks/ReentrantLock.html): the same basic behavior and semantics as the implicit monitor lock, with extended capabilities, and the lock/try/finally idiom.
[^barrier]: Oracle, [`java.util.concurrent.CyclicBarrier`, Java SE 21](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CyclicBarrier.html): a synchronization aid in which a fixed number of threads wait for each other at a barrier point.
[^fide]: FIDE, [Laws of Chess](https://handbook.fide.com/chapter/E012023), articles 1.4.1 (capturing the opponent's king is not allowed), 3.9.1 and 3.9.2 (check, even by a constrained piece; no move may expose or leave the own king in check), 3.10 (legal and illegal moves) and 5.2.1 (stalemate is a draw).
[^perft]: Chess Programming Wiki, [Perft Results](https://www.chessprogramming.org/Perft_Results): reference node counts for the initial position and several test positions, with captures, checks and checkmates at each depth.
