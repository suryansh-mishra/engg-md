package lld.cases.cache;

import java.util.concurrent.atomic.AtomicLong;

/** Test ticker: time moves only when the test says so. */
final class FakeTicker implements Ticker {
    private final AtomicLong now = new AtomicLong();

    @Override
    public long nanos() {
        return now.get();
    }

    void advance(long nanos) {
        now.addAndGet(nanos);
    }
}
