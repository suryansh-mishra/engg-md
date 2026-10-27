package lld.m02.classesconstructionandinitializationorder;

import java.util.ArrayList;
import java.util.List;

/**
 * Records the order in which initialization steps run. Static, unsynchronized and meant for
 * single-threaded demonstrations only.
 */
public final class Trace {

    private static final List<String> EVENTS = new ArrayList<>();

    private Trace() {}

    public static void record(String event) {
        EVENTS.add(event);
    }

    public static void clear() {
        EVENTS.clear();
    }

    public static List<String> events() {
        return List.copyOf(EVENTS);
    }

    /** Records the event and returns the value, so it can be used inside a field initializer. */
    public static int recordAndReturn(String event, int value) {
        record(event);
        return value;
    }
}
