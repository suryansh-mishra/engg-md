package lld.m02.exceptionsandtrywithresources;

import java.util.List;
import java.util.Objects;

/**
 * A resource that records its lifecycle into a caller-supplied event list and can be told to
 * fail in {@code close()}. Single-threaded demonstration helper.
 */
public final class LoggedResource implements AutoCloseable {

    private final String name;
    private final List<String> events;
    private final boolean failOnClose;

    public LoggedResource(String name, List<String> events, boolean failOnClose) {
        this.name = Objects.requireNonNull(name, "name");
        this.events = Objects.requireNonNull(events, "events");
        this.failOnClose = failOnClose;
        events.add("open " + name);
    }

    public void use(boolean fail) {
        events.add("use " + name);
        if (fail) {
            throw new IllegalStateException("use failed: " + name);
        }
    }

    @Override
    public void close() {
        events.add("close " + name);
        if (failOnClose) {
            throw new IllegalStateException("close failed: " + name);
        }
    }
}
