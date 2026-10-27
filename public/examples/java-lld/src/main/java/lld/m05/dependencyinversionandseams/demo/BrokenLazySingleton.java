package lld.m05.dependencyinversionandseams.demo;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deliberately broken lazy singleton: check-then-act without synchronization. The hook runs
 * between the null check and the assignment so a test can force the bad interleaving
 * deterministically instead of hoping for it.
 */
public final class BrokenLazySingleton {
    private static final AtomicInteger CREATED = new AtomicInteger();
    private static BrokenLazySingleton instance;

    private BrokenLazySingleton() {
        CREATED.incrementAndGet();
    }

    public static BrokenLazySingleton getInstance(Runnable betweenCheckAndCreate) {
        if (instance == null) {
            betweenCheckAndCreate.run();
            instance = new BrokenLazySingleton();
        }
        return instance;
    }

    public static int created() {
        return CREATED.get();
    }

    /** Static state cannot be recreated per test, so the class needs a back door like this one. */
    public static void resetForTests() {
        instance = null;
        CREATED.set(0);
    }
}
