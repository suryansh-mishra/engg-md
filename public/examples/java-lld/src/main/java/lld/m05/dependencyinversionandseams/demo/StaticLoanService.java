package lld.m05.dependencyinversionandseams.demo;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import lld.m05.dependencyinversionandseams.Loan;

/**
 * Deliberately hard to test: it reads the wall clock directly and keeps its state in a static
 * map, so tests cannot choose the time and leak loans into each other.
 */
public final class StaticLoanService {
    private static final Map<String, Loan> LOANS = new HashMap<>();

    private StaticLoanService() {
    }

    public static Loan checkOut(String bookId, String member) {
        if (LOANS.containsKey(bookId)) {
            throw new IllegalStateException("already on loan: " + bookId);
        }
        Loan loan = new Loan(bookId, member, Instant.now().plus(Duration.ofDays(14)));
        LOANS.put(bookId, loan);
        return loan;
    }

    public static int loanCount() {
        return LOANS.size();
    }

    /** The only way a test can restore a clean state, and it must remember to call it. */
    public static void resetForTests() {
        LOANS.clear();
    }
}
