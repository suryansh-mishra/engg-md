package lld.cases.payments;

import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

/**
 * Append-only, single-currency, in-memory double-entry ledger. Entries are never updated or deleted; a balance is a
 * fold over entries, not a stored mutable number.
 *
 * <p>Thread safety: all methods are synchronized on the ledger, so an entry is visible entirely or not at all.
 */
public final class Ledger {
    private final Currency currency;
    private final List<JournalEntry> entries = new ArrayList<>();

    public Ledger(Currency currency) {
        this.currency = Objects.requireNonNull(currency, "currency");
    }

    public Currency currency() {
        return currency;
    }

    public synchronized void append(JournalEntry entry) {
        for (Posting posting : entry.postings()) {
            if (!posting.amount().currency().equals(currency)) {
                throw new IllegalArgumentException("ledger currency is " + currency + ", got " + posting.amount().currency());
            }
        }
        entries.add(entry);
    }

    /** Debits minus credits for the account. */
    public synchronized long balance(Account account) {
        long total = 0;
        for (JournalEntry entry : entries) {
            for (Posting posting : entry.postings()) {
                if (posting.account() == account) {
                    long signed = posting.side() == Side.DEBIT ? posting.amount().minor() : -posting.amount().minor();
                    total = Math.addExact(total, signed);
                }
            }
        }
        return total;
    }

    public synchronized long totalDebits() {
        return total(Side.DEBIT);
    }

    public synchronized long totalCredits() {
        return total(Side.CREDIT);
    }

    public synchronized List<JournalEntry> entries() {
        return List.copyOf(entries);
    }

    public synchronized List<JournalEntry> entriesFor(PaymentId payment) {
        return entries.stream().filter(entry -> entry.payment().equals(payment)).toList();
    }

    private long total(Side side) {
        long total = 0;
        for (JournalEntry entry : entries) {
            for (Posting posting : entry.postings()) {
                if (posting.side() == side) {
                    total = Math.addExact(total, posting.amount().minor());
                }
            }
        }
        return total;
    }
}
