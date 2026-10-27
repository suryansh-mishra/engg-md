package lld.cases.notifications;

/** In-memory retry: up to {@code maxAttempts} sends, pausing initialBackoff, 2x, 4x ... capped at maxBackoff. */
public record RetryPolicy(int maxAttempts, long initialBackoffNanos, long maxBackoffNanos) {
    public RetryPolicy {
        if (maxAttempts < 1 || initialBackoffNanos < 0 || maxBackoffNanos < initialBackoffNanos) {
            throw new IllegalArgumentException("need maxAttempts >= 1 and 0 <= initialBackoff <= maxBackoff");
        }
    }

    long nextBackoff(long current) {
        return current > maxBackoffNanos / 2 ? maxBackoffNanos : current * 2;
    }
}
