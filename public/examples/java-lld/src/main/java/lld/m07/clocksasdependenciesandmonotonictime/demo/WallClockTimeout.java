package lld.m07.clocksasdependenciesandmonotonictime.demo;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * BROKEN ON PURPOSE. Measures an elapsed timeout with the wall clock. A clock correction (NTP step, manual
 * change, VM resume) makes the "elapsed" value jump or go negative, so the timeout fires early or never.
 * The test in this lesson asserts that documented failure; do not copy this class.
 */
public final class WallClockTimeout {

    private final Clock clock;
    private final Instant started;
    private final Duration timeout;

    public WallClockTimeout(Clock clock, Duration timeout) {
        this.clock = clock;
        this.started = clock.instant();
        this.timeout = timeout;
    }

    public boolean hasElapsed() {
        return Duration.between(started, clock.instant()).compareTo(timeout) >= 0;
    }

    public Duration measured() {
        return Duration.between(started, clock.instant());
    }
}
