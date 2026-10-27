package lld.cases.cache;

/** A load for {@code key} failed (or was interrupted while waiting). The original failure is the cause. */
public final class CacheLoadException extends RuntimeException {
    private final transient Object key;

    public CacheLoadException(Object key, String message, Throwable cause) {
        super(message + " for key " + key, cause);
        this.key = key;
    }

    public Object key() {
        return key;
    }
}
