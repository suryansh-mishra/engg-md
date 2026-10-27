package lld.m08.volatilefinalfieldsandsafepublication;

import java.util.function.Supplier;

/**
 * Three correct ways to create an expensive shared object at most once, plus the cost of each.
 *
 * <p>Thread safety: every variant is thread-safe. The supplier runs exactly once per instance of
 * the variant (for the holder idiom, once per class initialization).
 */
public final class LazyInit {
    private LazyInit() {}

    /** Initialization-on-demand holder: class initialization is the synchronization. */
    public static final class Holder {
        private Holder() {}

        private static final class Slot {
            static final Object INSTANCE = HolderSource.create();
        }

        public static Object get() {
            return Slot.INSTANCE;
        }
    }

    /** Test seam for the holder variant: counts how often the initializer ran. */
    public static final class HolderSource {
        private static int created;

        private HolderSource() {}

        static synchronized Object create() {
            created++;
            return new Object();
        }

        public static synchronized int created() {
            return created;
        }
    }

    /** Double-checked locking: correct only because the field is volatile. */
    public static final class VolatileDcl<T> {
        private final Supplier<T> factory;
        private volatile T instance;

        public VolatileDcl(Supplier<T> factory) {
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

    /** The plain option: every call takes the monitor. */
    public static final class Synchronized<T> {
        private final Supplier<T> factory;
        private T instance;

        public Synchronized(Supplier<T> factory) {
            this.factory = factory;
        }

        public synchronized T get() {
            if (instance == null) {
                instance = factory.get();
            }
            return instance;
        }
    }
}
