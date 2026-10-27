package lld.cases.payments;

/** An idempotency key was reused for a request with a different fingerprint. Nothing was executed. */
public final class IdempotencyConflictException extends PaymentException {
    public IdempotencyConflictException(String key) {
        super("idempotency key reused with a different request: " + key);
    }
}
