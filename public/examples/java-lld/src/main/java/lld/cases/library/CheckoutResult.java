package lld.cases.library;

/** Outcome of {@link Library#checkOut}. A rejection never changes any state. */
public sealed interface CheckoutResult {
    record Loaned(Loan loan) implements CheckoutResult {
    }

    record Rejected(Rejection reason) implements CheckoutResult {
    }

    enum Rejection {
        UNKNOWN_TITLE,
        UNKNOWN_MEMBER,
        FINES_OUTSTANDING,
        LIMIT_REACHED,
        ALREADY_BORROWED,
        NO_COPY_AVAILABLE
    }
}
