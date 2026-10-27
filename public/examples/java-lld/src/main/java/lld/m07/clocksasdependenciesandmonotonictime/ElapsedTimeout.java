package lld.m07.clocksasdependenciesandmonotonictime;

import java.time.Duration;
import java.util.Objects;

/**
 * "Has {@code timeout} elapsed since I started?" is a duration question, answered with a ticker. The check is
 * written as {@code ticker.nanos() - start >= timeout}, which stays correct when the counter wraps around
 * (documented for {@link System#nanoTime()}); {@code ticker.nanos() >= start + timeout} does not.
 */
public final class ElapsedTimeout {

    private final Ticker ticker;
    private final long startNanos;
    private final long timeoutNanos;

    public ElapsedTimeout(Ticker ticker, Duration timeout) {
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must not be negative");
        }
        this.timeoutNanos = timeout.toNanos();
        this.startNanos = ticker.nanos();
    }

    public boolean hasElapsed() {
        return ticker.nanos() - startNanos >= timeoutNanos;
    }

    public Duration elapsed() {
        return Duration.ofNanos(ticker.nanos() - startNanos);
    }
}
