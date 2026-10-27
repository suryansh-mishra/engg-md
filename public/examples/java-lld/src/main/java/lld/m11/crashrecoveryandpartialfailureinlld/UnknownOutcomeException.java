package lld.m11.crashrecoveryandpartialfailureinlld;

/** The call may or may not have taken effect. This is neither success nor failure; recovery must find out. */
public final class UnknownOutcomeException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public UnknownOutcomeException(String message) {
        super(message);
    }
}
