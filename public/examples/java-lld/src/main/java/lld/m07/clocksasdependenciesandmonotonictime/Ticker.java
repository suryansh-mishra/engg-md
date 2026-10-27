package lld.m07.clocksasdependenciesandmonotonictime;

/**
 * Source of elapsed-time readings (my own abstraction over {@link System#nanoTime()}). Values have an arbitrary
 * origin and may be negative; only DIFFERENCES between two readings from the same ticker mean anything, and the
 * difference is a duration, not a date. Never mix with {@link java.time.Clock}.
 */
@FunctionalInterface
public interface Ticker {

    long nanos();

    static Ticker system() {
        return System::nanoTime;
    }
}
