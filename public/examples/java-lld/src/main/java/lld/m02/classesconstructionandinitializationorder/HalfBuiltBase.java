package lld.m02.classesconstructionandinitializationorder;

/**
 * BROKEN ON PURPOSE: the constructor calls an overridable method. The call dispatches to the
 * subclass before the subclass's own fields are assigned, so the override sees defaults.
 */
public class HalfBuiltBase {

    private final String summary;

    public HalfBuiltBase() {
        this.summary = describe();
    }

    protected String describe() {
        return "base";
    }

    public final String summary() {
        return summary;
    }
}
