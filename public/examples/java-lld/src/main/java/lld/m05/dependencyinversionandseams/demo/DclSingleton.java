package lld.m05.dependencyinversionandseams.demo;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Double-checked locking, correct only because the field is volatile (Java 5 and later memory
 * model). Without volatile a reader can observe a partially constructed object. The holder idiom
 * is simpler and needs no volatile.
 */
public final class DclSingleton {
    private static final AtomicInteger CREATED = new AtomicInteger();
    private static volatile DclSingleton instance;

    private DclSingleton() {
        CREATED.incrementAndGet();
    }

    public static DclSingleton getInstance() {
        DclSingleton local = instance;
        if (local == null) {
            synchronized (DclSingleton.class) {
                local = instance;
                if (local == null) {
                    local = new DclSingleton();
                    instance = local;
                }
            }
        }
        return local;
    }

    public static int created() {
        return CREATED.get();
    }

    public static void resetForTests() {
        synchronized (DclSingleton.class) {
            instance = null;
            CREATED.set(0);
        }
    }
}
