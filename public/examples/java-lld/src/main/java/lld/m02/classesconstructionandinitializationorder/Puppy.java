package lld.m02.classesconstructionandinitializationorder;

/** Leaf class of the trace hierarchy. */
public final class Puppy extends Dog {

    static {
        Trace.record("Puppy static init");
    }

    public Puppy() {
        super();
        Trace.record("Puppy constructor body");
    }
}
