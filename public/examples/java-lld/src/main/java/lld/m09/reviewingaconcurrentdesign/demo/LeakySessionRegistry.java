package lld.m09.reviewingaconcurrentdesign.demo;

import java.util.HashSet;
import java.util.Set;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel.Level;

/**
 * Broken on purpose: every method is synchronized, but {@link #ids()} hands out the guarded
 * mutable set itself. Whoever holds it can change registry state without the lock, and iterating
 * it races with {@link #register}.
 */
@SafetyLevel(Level.NOT_THREAD_SAFE)
public final class LeakySessionRegistry {
    private final Set<String> ids = new HashSet<>();

    public synchronized boolean register(String id) {
        return ids.add(id);
    }

    public synchronized int count() {
        return ids.size();
    }

    public synchronized Set<String> ids() {
        return ids;
    }
}
