package lld.m07.clocksasdependenciesandmonotonictime;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/** Test ticker that only moves when told to; thread-safe. Can start anywhere, including near overflow. */
public final class ManualTicker implements Ticker {

    private final AtomicLong nanos;

    public ManualTicker(long startNanos) {
        this.nanos = new AtomicLong(startNanos);
    }

    public void advance(Duration d) {
        nanos.addAndGet(d.toNanos());
    }

    @Override
    public long nanos() {
        return nanos.get();
    }
}
