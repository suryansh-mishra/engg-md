package lld.m08.synchronizedmonitorsandvisibility;

import java.util.Objects;

/**
 * A one-element hand-off built on a monitor, {@code wait} and {@code notifyAll}.
 *
 * <p>The state predicate is {@code slot != null}. Both sides test it in a loop because a waiting
 * thread may be woken without the predicate holding (JLS 17.2.1 permits spurious wake-ups, and a
 * notified thread must re-acquire the monitor before it can run). Everything the producer wrote
 * before {@link #put(Object)} is visible to the consumer after {@link #take()} returns, because
 * the producer's unlock happens-before the consumer's lock.
 *
 * <p>Thread safety: thread-safe; {@code slot} is guarded by {@code this}. Both blocking methods
 * are interruptible and do not swallow the interrupt.
 */
public final class SingleSlotMailbox<T> {
    private T slot;

    public synchronized void put(T value) throws InterruptedException {
        Objects.requireNonNull(value, "value");
        while (slot != null) {
            wait();
        }
        slot = value;
        notifyAll();
    }

    public synchronized T take() throws InterruptedException {
        while (slot == null) {
            wait();
        }
        T value = slot;
        slot = null;
        notifyAll();
        return value;
    }
}
