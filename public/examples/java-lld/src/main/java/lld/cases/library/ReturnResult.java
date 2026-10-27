package lld.cases.library;

import java.time.LocalDate;

/** Outcome of {@link Library#returnCopy}. */
public sealed interface ReturnResult {
    /** The loan ended on {@code returnedOn}; {@code fineCents} is now owed by the member. */
    record Returned(Loan loan, LocalDate returnedOn, long fineCents) implements ReturnResult {
    }

    record Rejected(Rejection reason) implements ReturnResult {
    }

    enum Rejection {
        UNKNOWN_COPY,
        NOT_ON_LOAN
    }
}
