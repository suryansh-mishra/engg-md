package lld.m05.dependencyinversionandseams;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Loan rules: 14-day loans, 25 cents per full overdue day. Time and storage arrive through the
 * constructor, so the class reads no global state and a test controls both.
 *
 * <p>Thread safety: no mutable fields; atomicity of check-out comes from
 * {@link LoanRepository#saveIfAbsent}.
 */
public final class LoanService {
    public static final Duration LOAN_PERIOD = Duration.ofDays(14);
    public static final int FEE_CENTS_PER_DAY = 25;

    private final Clock clock;
    private final LoanRepository loans;

    public LoanService(Clock clock, LoanRepository loans) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.loans = Objects.requireNonNull(loans, "loans");
    }

    public Loan checkOut(String bookId, String member) {
        Loan loan = new Loan(bookId, member, clock.instant().plus(LOAN_PERIOD));
        if (!loans.saveIfAbsent(loan)) {
            throw new IllegalStateException("already on loan: " + bookId);
        }
        return loan;
    }

    /** @return the late fee in cents; zero when returned on or before the due instant. */
    public int giveBack(String bookId) {
        Loan loan = loans.remove(bookId)
                .orElseThrow(() -> new IllegalStateException("not on loan: " + bookId));
        Instant now = clock.instant();
        if (!now.isAfter(loan.dueAt())) {
            return 0;
        }
        return (int) Duration.between(loan.dueAt(), now).toDays() * FEE_CENTS_PER_DAY;
    }
}
