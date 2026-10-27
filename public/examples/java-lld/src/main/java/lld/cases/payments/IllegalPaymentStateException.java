package lld.cases.payments;

public final class IllegalPaymentStateException extends PaymentException {
    public IllegalPaymentStateException(PaymentId id, PaymentStatus status, String attempted) {
        super("cannot " + attempted + " payment " + id.value() + " in status " + status);
    }
}
