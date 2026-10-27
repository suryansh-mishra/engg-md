package lld.cases.cache;

/** Monotonic elapsed-time source in nanoseconds. Only differences between two readings are meaningful. */
@FunctionalInterface
public interface Ticker {
    long nanos();

    static Ticker system() {
        return System::nanoTime;
    }
}
