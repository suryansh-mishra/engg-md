package lld.cases.ratelimiter;

import java.util.concurrent.atomic.AtomicLong;

/** Test ticker: time moves only when the test says so; the origin can be placed anywhere, including near overflow. */
final class FakeTicker implements Ticker {
    private final AtomicLong now;

    FakeTicker() {
        this(0);
    }

    FakeTicker(long start) {
        this.now = new AtomicLong(start);
    }

    @Override
    public long nanos() {
        return now.get();
    }

    void advance(long nanos) {
        now.addAndGet(nanos);
    }
}
