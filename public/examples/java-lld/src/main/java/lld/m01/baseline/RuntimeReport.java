package lld.m01.baseline;

import java.util.Objects;

/**
 * Records which Java runtime produced a result, so evidence in a lesson can be checked.
 *
 * <p>The build compiles with {@code --release 21}, which limits the language level and the
 * visible API to Java 21. The <em>runtime</em> is a separate fact, so this record keeps it
 * explicit. Instances are immutable and safe to share between threads.
 */
public record RuntimeReport(int feature, String versionString, String vmName) {

    /** The only runtime feature release this course treats as authoritative evidence. */
    public static final int BASELINE_FEATURE = 21;

    public RuntimeReport {
        Objects.requireNonNull(versionString, "versionString");
        Objects.requireNonNull(vmName, "vmName");
        if (feature < 1) {
            throw new IllegalArgumentException("feature must be positive: " + feature);
        }
    }

    public static RuntimeReport of(Runtime.Version version, String vmName) {
        return new RuntimeReport(version.feature(), version.toString(), vmName);
    }

    public static RuntimeReport current() {
        return of(Runtime.version(), System.getProperty("java.vm.name", "unknown"));
    }

    /** True only when the runtime is exactly the baseline release, not merely newer. */
    public boolean isBaseline() {
        return feature == BASELINE_FEATURE;
    }

    /** A one-line string suitable for pasting under a test result. */
    public String evidenceLine() {
        String status = isBaseline() ? "baseline" : "NOT baseline (expected " + BASELINE_FEATURE + ")";
        return "java " + versionString + " (" + vmName + ") - " + status;
    }
}
