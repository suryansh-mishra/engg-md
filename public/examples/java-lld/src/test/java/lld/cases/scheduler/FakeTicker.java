package lld.cases.scheduler;

import java.util.concurrent.atomic.AtomicLong;

/** Test ticker: time moves only when the test (or a task standing in for elapsed work) says so. */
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
