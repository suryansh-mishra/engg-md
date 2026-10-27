package lld.m02.classesconstructionandinitializationorder;

/** Middle class: its constructor implicitly calls {@code super()} first. */
public class Dog extends Animal {

    static {
        Trace.record("Dog static init");
    }

    private final String breed = describeBreed();

    public Dog() {
        Trace.record("Dog constructor body (breed=" + breed + ")");
    }

    private static String describeBreed() {
        Trace.record("Dog field initializer");
        return "mixed";
    }
}
