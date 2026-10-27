package lld.m09.reviewingaconcurrentdesign;

import java.util.HashSet;
import java.util.Set;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel.Level;

/**
 * A registry of active session ids.
 *
 * <p>Guarded by {@code this}: {@code ids}. The mutable set never leaves the class: {@link #ids()}
 * returns an immutable copy made under the lock, so callers can iterate it at leisure without
 * affecting, or being affected by, concurrent registrations. The price is a copy per call; if
 * that is too expensive the answer is a narrower query method, not exposing the set.
 *
 * <p>Thread safety: thread-safe.
 */
@SafetyLevel(Level.THREAD_SAFE)
public final class SessionRegistry {
    private final Set<String> ids = new HashSet<>();

    public synchronized boolean register(String id) {
        return ids.add(id);
    }

    public synchronized boolean unregister(String id) {
        return ids.remove(id);
    }

    public synchronized int count() {
        return ids.size();
    }

    public synchronized Set<String> ids() {
        return Set.copyOf(ids);
    }
}
