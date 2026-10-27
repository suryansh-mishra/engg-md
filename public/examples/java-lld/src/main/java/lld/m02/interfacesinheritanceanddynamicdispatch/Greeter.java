package lld.m02.interfacesinheritanceanddynamicdispatch;

/** An interface with one abstract method and one default method built on it. */
public interface Greeter {

    String name();

    default String greet() {
        return "hello " + name();
    }
}
