package lld.cases.ratelimiter;

import java.util.Objects;

/**
 * Single-key fixed-window counter, included to show the trade-off: it admits {@code limit} requests per window, but a
 * burst straddling a window boundary can admit up to {@code 2 * limit} within one window length. Windows are aligned to
 * the construction tick. Thread safety: all methods synchronized.
 */
public final class FixedWindowCounter {
    private final long limit;
    private final long windowNanos;
    private final Ticker ticker;
    private final long origin;
    private long currentWindow;
    private long used;

    public FixedWindowCounter(long limit, long windowNanos, Ticker ticker) {
        if (limit < 1 || windowNanos < 1) {
            throw new IllegalArgumentException("limit and windowNanos must be >= 1");
        }
        this.limit = limit;
        this.windowNanos = windowNanos;
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.origin = ticker.nanos();
    }

    public synchronized boolean tryAcquire() {
        long window = (ticker.nanos() - origin) / windowNanos;
        if (window != currentWindow) {
            currentWindow = window;
            used = 0;
        }
        if (used >= limit) {
            return false;
        }
        used++;
        return true;
    }
}
