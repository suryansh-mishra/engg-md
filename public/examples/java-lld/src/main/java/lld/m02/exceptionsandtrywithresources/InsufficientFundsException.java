package lld.m02.exceptionsandtrywithresources;

/**
 * A checked exception: part of the method signature, so callers must catch it or declare it.
 * Used for a failure the caller is expected to handle (an overdraft), not for programming errors.
 */
public final class InsufficientFundsException extends Exception {

    private static final long serialVersionUID = 1L;

    private final long shortfallCents;

    public InsufficientFundsException(long shortfallCents) {
        super("short by " + shortfallCents + " cents");
        this.shortfallCents = shortfallCents;
    }

    public long shortfallCents() {
        return shortfallCents;
    }
}
