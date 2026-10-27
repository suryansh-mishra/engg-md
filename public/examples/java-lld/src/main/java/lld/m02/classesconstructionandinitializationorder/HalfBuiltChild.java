package lld.m02.classesconstructionandinitializationorder;

/** Subclass whose override runs while its own {@code label} is still {@code null}. */
public final class HalfBuiltChild extends HalfBuiltBase {

    private final String label;

    public HalfBuiltChild(String label) {
        super();
        this.label = label;
    }

    @Override
    protected String describe() {
        return "child:" + label;
    }

    public String liveDescription() {
        return describe();
    }
}
