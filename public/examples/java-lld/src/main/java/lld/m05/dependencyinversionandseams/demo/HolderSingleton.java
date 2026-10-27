package lld.m05.dependencyinversionandseams.demo;

/**
 * Initialization-on-demand holder: the instance is created when the nested class first
 * initializes, which the JVM performs under an initialization lock (JLS 12.4.2), so no explicit
 * synchronization or volatile is needed.
 */
public final class HolderSingleton {
    private HolderSingleton() {
    }

    private static final class Holder {
        static final HolderSingleton INSTANCE = new HolderSingleton();
    }

    public static HolderSingleton getInstance() {
        return Holder.INSTANCE;
    }
}
