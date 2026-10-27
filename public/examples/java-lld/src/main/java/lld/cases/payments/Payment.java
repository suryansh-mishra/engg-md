package lld.cases.payments;

/** Immutable snapshot of a payment. {@code inDoubt} is true while one operation has an unknown gateway outcome. */
public record Payment(PaymentId id, PaymentStatus status, Money authorized, Money captured, Money refunded,
        boolean inDoubt) { }
