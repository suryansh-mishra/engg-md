package lld.m05.dependencyinversionandseams.demo;

/**
 * Eager singleton: created when the class initializes, so creation is thread safe. The hazard is
 * not creation but the mutable global it exposes: every caller in the JVM shares {@code region},
 * so one test's change is visible to every later test.
 */
public final class EagerSingleton {
    public static final String DEFAULT_REGION = "EU";
    private static final EagerSingleton INSTANCE = new EagerSingleton();

    private volatile String region = DEFAULT_REGION;

    private EagerSingleton() {
    }

    public static EagerSingleton getInstance() {
        return INSTANCE;
    }

    public String region() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }
}
