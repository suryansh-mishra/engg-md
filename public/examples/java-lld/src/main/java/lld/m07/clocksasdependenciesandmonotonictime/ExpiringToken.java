package lld.m07.clocksasdependenciesandmonotonictime;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * A credential valid until an absolute point on the calendar ("not after 12:00Z"). The deadline is a date, so
 * the question "is it expired?" belongs to the wall clock. If the wall clock is corrected backwards, a token
 * can become valid again, which is the correct reading of a calendar deadline.
 */
public final class ExpiringToken {

    private final Clock clock;
    private final Instant notAfter;

    public ExpiringToken(Clock clock, Instant notAfter) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.notAfter = Objects.requireNonNull(notAfter, "notAfter");
    }

    public boolean isExpired() {
        return !clock.instant().isBefore(notAfter);
    }
}
