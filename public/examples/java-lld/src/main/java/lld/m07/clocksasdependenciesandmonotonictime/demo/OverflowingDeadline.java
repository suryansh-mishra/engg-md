package lld.m07.clocksasdependenciesandmonotonictime.demo;

import java.time.Duration;
import java.util.Objects;
import lld.m07.clocksasdependenciesandmonotonictime.Ticker;

/**
 * BROKEN ON PURPOSE. Compares an absolute counter reading with {@code start + timeout}. Because
 * {@link System#nanoTime()} has an arbitrary origin and wraps, the sum can overflow and flip the answer.
 */
public final class OverflowingDeadline {

    private final Ticker ticker;
    private final long deadlineNanos;

    public OverflowingDeadline(Ticker ticker, Duration timeout) {
        this.ticker = Objects.requireNonNull(ticker);
        this.deadlineNanos = ticker.nanos() + timeout.toNanos();
    }

    public boolean hasElapsed() {
        return ticker.nanos() >= deadlineNanos;
    }
}
