package lld.m08.volatilefinalfieldsandsafepublication.demo;

import java.util.function.Supplier;

/**
 * Broken on purpose, and honestly labelled: double-checked locking without {@code volatile}.
 * The fast-path read of {@code instance} is a data race with the write inside the lock, so JLS
 * 17.4.5 gives a reader that sees the reference no promise about the writes that built the
 * object. Whether a particular JVM and CPU ever exhibit the problem is not something this
 * repository demonstrates; no test asserts a failure.
 *
 * <p>Thread safety: NOT correctly synchronized.
 */
public final class RacyDcl<T> {
    private final Supplier<T> factory;
    private T instance;

    public RacyDcl(Supplier<T> factory) {
        this.factory = factory;
    }

    public T get() {
        T local = instance;
        if (local == null) {
            synchronized (this) {
                local = instance;
                if (local == null) {
                    local = factory.get();
                    instance = local;
                }
            }
        }
        return local;
    }
}
