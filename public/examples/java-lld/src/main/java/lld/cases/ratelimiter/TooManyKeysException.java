package lld.cases.ratelimiter;

/**
 * The key table is full and every tracked bucket is partly drained, so none can be dropped without forgetting
 * consumption. The limiter fails closed instead of admitting an untracked key or exceeding its memory bound.
 */
public final class TooManyKeysException extends RuntimeException {
    public TooManyKeysException(int maxKeys) {
        super("rate limiter tracks the maximum of " + maxKeys + " active keys");
    }
}
