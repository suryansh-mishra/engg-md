package lld.m02.interfacesinheritanceanddynamicdispatch;

import java.util.List;

/**
 * The six calls of the lesson's dispatch table. The static type of each receiver is
 * {@code Base}, the run-time type is {@code Derived}. Predict each result before reading the
 * test. Stateless; thread-safe.
 */
public final class DispatchTable {

    private DispatchTable() {}

    public static List<String> sixCalls() {
        Base receiver = new Derived();
        Object asObject = "text";
        String asString = "text";
        Greeter greeter = (Derived) receiver;
        return List.of(
                receiver.who(),            // 1 overridden: chosen by run-time type
                receiver.over(asString),   // 2 overload chosen at compile time: over(String)
                receiver.over(asObject),   // 3 overload over(Object) at compile time, override at run time
                receiver.field,            // 4 fields are not dispatched: static type decides
                greeter.greet(),           // 5 default method calls the overridden abstract method
                Base.kind());              // 6 static methods belong to the class named
    }
}
