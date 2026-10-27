package lld.m02.classesconstructionandinitializationorder;

/**
 * The fix for {@link HalfBuiltBase}: no overridable call in a constructor. The summary is
 * computed on demand from fully built state, and the class is final.
 */
public final class FixedReport {

    private final String label;

    public FixedReport(String label) {
        this.label = java.util.Objects.requireNonNull(label, "label");
    }

    public String summary() {
        return "report:" + label;
    }
}
