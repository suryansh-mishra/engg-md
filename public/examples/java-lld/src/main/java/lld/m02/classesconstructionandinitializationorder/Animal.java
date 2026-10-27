package lld.m02.classesconstructionandinitializationorder;

/** Root of a three-class hierarchy used to trace initialization order. Single-threaded demo. */
public class Animal {

    static {
        Trace.record("Animal static init");
    }

    private final int legs = Trace.recordAndReturn("Animal field initializer", 4);

    {
        Trace.record("Animal instance init block");
    }

    public Animal() {
        Trace.record("Animal constructor body (legs=" + legs + ")");
    }
}
