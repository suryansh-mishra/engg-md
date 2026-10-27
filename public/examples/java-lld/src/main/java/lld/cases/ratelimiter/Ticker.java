package lld.cases.ratelimiter;

/** Monotonic elapsed-time source in nanoseconds; only differences between readings are meaningful. */
@FunctionalInterface
public interface Ticker {
    long nanos();

    static Ticker system() {
        return System::nanoTime;
    }
}
