package lld.m08.deadlocklivelockstarvationandcontention.demo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Broken on purpose: calls listeners while holding the lock (an "alien method" call). A listener
 * that blocks on another thread which needs this lock turns into a deadlock; here the symptom
 * that tests can see deterministically is that the lock is held during the callback.
 *
 * <p>Thread safety: lock-correct, but not deadlock-safe.
 */
public final class CallbackUnderLockEvents<E> {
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
        lock.lock();
        try {
            for (Consumer<E> listener : listeners) {
                listener.accept(event);
            }
        } finally {
            lock.unlock();
        }
    }

    public boolean lockHeldByCurrentThread() {
        return lock.isHeldByCurrentThread();
    }

    public boolean isLockedByAnyone() {
        return lock.isLocked();
    }
}
