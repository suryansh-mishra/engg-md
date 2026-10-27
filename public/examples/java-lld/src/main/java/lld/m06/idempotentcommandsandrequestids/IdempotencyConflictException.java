package lld.m06.idempotentcommandsandrequestids;

/** The same key arrived with a different request. Never replay or execute; the caller has a bug. */
public final class IdempotencyConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public IdempotencyConflictException(String key) {
        super("idempotency key reused with a different request: " + key);
    }
}
