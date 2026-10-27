package lld.m08.deadlocklivelockstarvationandcontention;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.concurrent.locks.ReentrantLock;

/**
 * An event source that follows the "open call" rule: it copies the listener list while holding
 * its lock and calls the listeners after releasing it.
 *
 * <p>Guarded by {@code lock}: {@code listeners}. A listener runs on the publishing thread with no
 * lock of this class held, so a listener that calls back into this object, or into a thread that
 * needs this object's lock, cannot form a cycle through it.
 *
 * <p>Thread safety: thread-safe. A listener added during a publish is not called for that publish.
 */
public final class OpenCallEvents<E> {
    private final ReentrantLock lock = new ReentrantLock();
    private final List<Consumer<E>> listeners = new ArrayList<>();

    public void subscribe(Consumer<E> listener) {
        lock.lock();
        try {
            listeners.add(listener);
        } finally {
            lock.unlock();
        }
    }

    public void publish(E event) {
        List<Consumer<E>> snapshot;
        lock.lock();
        try {
            snapshot = List.copyOf(listeners);
        } finally {
            lock.unlock();
        }
        for (Consumer<E> listener : snapshot) {
            listener.accept(event);
        }
    }

    /** True if the calling thread holds this object's lock; used by tests to check the open call. */
    public boolean lockHeldByCurrentThread() {
        return lock.isHeldByCurrentThread();
    }
}
