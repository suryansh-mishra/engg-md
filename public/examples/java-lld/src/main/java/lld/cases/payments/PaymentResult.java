package lld.cases.payments;

/** Outcome of a command. {@code replayed} is true when an earlier request with the same key supplied the answer. */
public record PaymentResult(Payment payment, Operation operation, boolean replayed) { }
