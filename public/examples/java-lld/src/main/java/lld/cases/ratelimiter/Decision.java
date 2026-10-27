package lld.cases.ratelimiter;

/**
 * Outcome of one admission attempt. {@code remaining} is the token count after the decision;
 * {@code retryAfterNanos} is 0 when allowed, otherwise the earliest wait after which the same request could succeed
 * if no one else consumes tokens (Long.MAX_VALUE if that wait does not fit in a long).
 */
public record Decision(boolean allowed, long remaining, long retryAfterNanos) {
}
