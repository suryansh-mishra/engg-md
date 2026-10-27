package lld.m02.interfacesinheritanceanddynamicdispatch;

/** Superclass for the six-call dispatch table. Stateless apart from one hidden field. */
public class Base {

    public final String field = "Base.field";

    public String who() {
        return "Base.who";
    }

    public String over(Object argument) {
        return "Base.over(Object)";
    }

    public String over(String argument) {
        return "Base.over(String)";
    }

    public static String kind() {
        return "Base.kind";
    }
}
