package lld.cases.payments;

public final class UnknownPaymentException extends PaymentException {
    public UnknownPaymentException(PaymentId id) {
        super("unknown payment: " + id.value());
    }
}
