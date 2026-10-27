package lld.m14.readinessgatesandtheseniorprincipalbar;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * The held-out transfer prompts for gate G6, with the criteria an assessor applies. The criteria
 * describe what a strong answer must show; they are not solutions. Draw with a seeded
 * {@link #draw} so that no prompt repeats across a learner's three mocks.
 */
public final class PromptBank {

    private PromptBank() {}

    public record Prompt(String name, String statement, List<String> criteria) {
        public Prompt {
            criteria = List.copyOf(criteria);
        }
    }

    public static final List<Prompt> ALL = List.of(
            new Prompt("ATM",
                    "Design the software model of one ATM: insert a card, check a PIN, show a balance, withdraw cash from the "
                            + "cash cassette, print a receipt. The bank is a remote service you can call.",
                    List.of(
                            "Scope excludes hardware drivers and network protocols and says so; deposits are in or out explicitly.",
                            "A session state machine names illegal transitions, such as withdraw before the PIN is accepted.",
                            "Amounts are integer minor units; dispensed bills sum to the amount and cassette counts never go below zero.",
                            "The unknown-outcome case is addressed: the bank debited but the dispenser failed, or the call timed out. "
                                    + "The answer names who is the guarantor and how a retry stays safe.",
                            "PIN attempt limiting is an invariant with an owner, and the PIN is never stored or logged.",
                            "Bill selection is justified: when greedy dispensing is correct, and what happens when exact change is impossible.",
                            "The concurrency stance is stated: one user per machine, so commands are serialized.")),
            new Prompt("Connect Four",
                    "Design a two-player Connect Four game: players drop discs into columns, the game detects a win or a draw "
                            + "and rejects illegal moves.",
                    List.of(
                            "The game object owns the board and enforces: turns alternate, a full column rejects a move, no moves after the end.",
                            "A move result type distinguishes accepted, rejected and game-over outcomes without exceptions for expected cases.",
                            "Win detection scans only the four lines through the last disc rather than the whole board, and the answer says why.",
                            "Board representation and mutability are chosen with a reason; defensive copies for any exposed view.",
                            "Tests are table-driven across the four directions and include a draw and a rejected move.",
                            "The concurrency stance is stated even if the answer is 'turn-based, one lock if shared'.")),
            new Prompt("In-memory file system",
                    "Design an in-memory file system: create directories and files by path, write and read file contents, list a "
                            + "directory, delete, and move.",
                    List.of(
                            "A sealed or otherwise closed file/directory model, with ownership: a directory owns its children.",
                            "Path handling is specified: absolute only or relative too, duplicate separators, '.' and '..', and rejection rules.",
                            "Invariants: names are unique within a directory; the root cannot be removed; a directory cannot move into its own subtree.",
                            "Move is failure-atomic: it either completes or leaves both parents unchanged.",
                            "File contents are copied at the boundary, not shared with callers.",
                            "Listing order is specified; the locking choice (whole tree versus per directory) is justified with its cost.")),
            new Prompt("Text editor with undo",
                    "Design the core of a text editor: insert text, delete a range, move a cursor, undo and redo.",
                    List.of(
                            "A text representation is chosen with the cost of insert and delete stated (for example gap buffer, rope or lines).",
                            "Undo is either command objects with inverses or snapshots, and the trade-off in memory and complexity is named.",
                            "A new edit after an undo clears the redo history; the answer states this rule as an invariant.",
                            "The cursor stays within 0..length after every operation, with an enforcing owner.",
                            "History is bounded or the answer explains why it is not; typing may be coalesced into one undo step.",
                            "The answer notices that Java chars are UTF-16 code units and says what the cursor counts.")),
            new Prompt("In-process pub/sub",
                    "Design an in-process publish/subscribe bus: topics, subscribe, unsubscribe, publish to every current "
                            + "subscriber. Handlers may be slow or may throw.",
                    List.of(
                            "Delivery semantics are stated: synchronous or asynchronous, ordering per topic, at-most-once within one process.",
                            "A failing handler does not stop delivery to others and the failure is surfaced somewhere, not swallowed.",
                            "No handler is called while holding the bus's lock, with the reason given.",
                            "Unsubscribe during a publish is defined; the subscriber list strategy (copy-on-write or locked copy) is justified.",
                            "If async, the queue is bounded and the overflow policy is chosen and tested; shutdown behaviour is stated.",
                            "Memory leaks from subscribers that never unsubscribe are noticed.")),
            new Prompt("Logging framework",
                    "Design a small logging framework: levels, named loggers, appenders such as console and file, and a message "
                            + "format. Many threads log at once.",
                    List.of(
                            "Level filtering happens before the message is formatted, and the answer says why that matters.",
                            "Appenders are an abstraction with at least two implementations, and the answer names the axis of change that justifies it.",
                            "Logger levels inherit from a parent or default; the lookup rule is stated.",
                            "One appender failing never breaks the caller or the other appenders.",
                            "If logging is asynchronous, the queue is bounded, the drop policy is chosen, and what is lost at shutdown is stated.",
                            "Time comes from an injected clock so formatting is testable; global mutable static state is avoided or defended.")),
            new Prompt("Limit order book",
                    "Design a limit order book for one instrument: add buy and sell limit orders, cancel an order, match by price "
                            + "then arrival time, and report the trades produced.",
                    List.of(
                            "Prices are integer ticks and quantities integers; no floating point anywhere.",
                            "Each price level keeps arrival order, enforced by a sequence number, and the level structure is sorted.",
                            "The book is never crossed after matching: the best bid is below the best ask. This is an invariant with a test.",
                            "Partial fills are handled, and the trade executes at the resting order's price, with the rule stated.",
                            "Cancel by id is cheap, and the answer says how: an index from id to order.",
                            "Matching is sequential by design: a single writer thread or lock, with a queue of commands in front, justified.")),
            new Prompt("URL shortener (class design)",
                    "Design the classes for a process-local URL shortener: shorten a URL to a code, resolve a code to the URL, with "
                            + "optional custom aliases and optional expiry.",
                    List.of(
                            "A code generation strategy is chosen and its collision behaviour stated (counter with base-62, or random with retry).",
                            "Shortening the same URL twice has a defined result, and the choice is justified.",
                            "Claiming a code is atomic: a single check-and-insert operation, not a check followed by an insert.",
                            "Alias conflicts and invalid URLs produce typed results, not a null or a generic exception.",
                            "Expiry uses an injected clock; resolve of an expired code behaves as specified and is tested.",
                            "The production-boundary note names a database unique constraint and distributed id generation, linking to the HLD course.")));

    /**
     * Draws {@code count} prompts with a seeded shuffle, skipping names already used. Seeded so a
     * learner's sequence is reproducible and auditable.
     */
    public static List<Prompt> draw(long seed, int count, Set<String> alreadyUsed) {
        List<Prompt> pool = new ArrayList<>();
        for (Prompt p : ALL) {
            if (!alreadyUsed.contains(p.name())) {
                pool.add(p);
            }
        }
        if (count > pool.size()) {
            throw new IllegalArgumentException("only " + pool.size() + " unused prompts, asked for " + count);
        }
        java.util.Collections.shuffle(pool, new Random(seed));
        return List.copyOf(pool.subList(0, count));
    }
}
