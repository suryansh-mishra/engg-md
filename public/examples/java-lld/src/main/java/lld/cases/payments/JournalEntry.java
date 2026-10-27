package lld.cases.payments;

import java.util.List;
import java.util.Objects;

/**
 * One balanced ledger transaction. The constructor enforces the double-entry rule: at least two postings, one
 * currency, and total debits equal total credits. An unbalanced entry cannot be constructed.
 */
public record JournalEntry(PaymentId payment, String memo, List<Posting> postings) {
    public JournalEntry {
        Objects.requireNonNull(payment, "payment");
        Objects.requireNonNull(memo, "memo");
        postings = List.copyOf(postings);
        if (postings.size() < 2) {
            throw new IllegalArgumentException("an entry needs at least two postings");
        }
        long debits = 0;
        long credits = 0;
        for (Posting posting : postings) {
            if (!posting.amount().currency().equals(postings.get(0).amount().currency())) {
                throw new IllegalArgumentException("one entry must use one currency");
            }
            if (posting.side() == Side.DEBIT) {
                debits = Math.addExact(debits, posting.amount().minor());
            } else {
                credits = Math.addExact(credits, posting.amount().minor());
            }
        }
        if (debits != credits) {
            throw new IllegalArgumentException("unbalanced entry: debits " + debits + " != credits " + credits);
        }
    }
}
