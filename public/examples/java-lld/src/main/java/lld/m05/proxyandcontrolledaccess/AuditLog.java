package lld.m05.proxyandcontrolledaccess;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/** Keeps at most {@code capacity} of the most recent entries. */
public final class AuditLog {
    private final int capacity;
    private final Deque<String> entries = new ArrayDeque<>();

    public AuditLog(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1");
        }
        this.capacity = capacity;
    }

    public synchronized void record(String entry) {
        if (entries.size() == capacity) {
            entries.removeFirst();
        }
        entries.addLast(entry);
    }

    public synchronized List<String> entries() {
        return List.copyOf(entries);
    }
}
