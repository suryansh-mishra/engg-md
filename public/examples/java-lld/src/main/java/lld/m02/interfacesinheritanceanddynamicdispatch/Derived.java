package lld.m02.interfacesinheritanceanddynamicdispatch;

/**
 * Overrides {@code who} and {@code over(Object)} only. It also declares a field with the same
 * name as the superclass's (the field is hidden, not overridden) and a static method with the
 * same signature as the superclass's (hidden, not overridden).
 */
public class Derived extends Base implements Greeter {

    public final String field = "Derived.field";

    @Override
    public String who() {
        return "Derived.who";
    }

    @Override
    public String over(Object argument) {
        return "Derived.over(Object)";
    }

    public static String kind() {
        return "Derived.kind";
    }

    @Override
    public String name() {
        return "derived";
    }
}
