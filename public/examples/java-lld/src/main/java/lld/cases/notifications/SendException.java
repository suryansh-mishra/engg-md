package lld.cases.notifications;

/** A provider call failed. {@code retryable} says whether trying the same message again could succeed. */
public final class SendException extends Exception {
    private final boolean retryable;

    public SendException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public SendException(String message, boolean retryable) {
        this(message, retryable, null);
    }

    public boolean retryable() {
        return retryable;
    }
}
