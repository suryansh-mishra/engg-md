package lld.m11.dedupeoutboxandsideeffects;

/** The outcome of a call is unknown: the provider may or may not have acted. The only safe reaction is to retry with the same key. */
public final class UnknownOutcomeException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public UnknownOutcomeException(String message) {
        super(message);
    }
}
