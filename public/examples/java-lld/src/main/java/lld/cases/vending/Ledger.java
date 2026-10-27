package lld.cases.vending;

/**
 * Cumulative money accounting in cents. The conservation law is
 * {@code inserted == revenue + returned + escrow + credit}: every accepted cent is either earned,
 * paid back, held in escrow after an unknown dispense outcome, or still credit in the open session.
 */
public record Ledger(long inserted, long revenue, long returned, long escrow, long credit) {
    public boolean balanced() {
        return inserted == revenue + returned + escrow + credit;
    }
}
