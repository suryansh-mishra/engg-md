package lld.m08.locksconditionsandlockordering;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A fixed-capacity FIFO buffer guarded by one {@link ReentrantLock} with two conditions.
 *
 * <p>Invariant, guarded by {@code lock}: {@code 0 <= count <= items.length}, and the live
 * elements are the {@code count} slots starting at {@code head}. The two wait predicates are
 * {@code count < capacity} ({@code notFull}) and {@code count > 0} ({@code notEmpty}); every wait
 * is in a loop because {@code Condition.await} may return spuriously. Interrupts propagate as
 * {@link InterruptedException}; no method swallows them.
 *
 * <p>Thread safety: thread-safe. Each successful {@code put} happens-before the {@code take} that
 * removes that element (both go through the same lock).
 */
public final class BoundedBuffer<T> {
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notFull = lock.newCondition();
    private final Condition notEmpty = lock.newCondition();
    private final Object[] items;
    private int head;
    private int count;
    private int highWaterMark;

    public BoundedBuffer(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.items = new Object[capacity];
    }

    public void put(T value) throws InterruptedException {
        Objects.requireNonNull(value, "value");
        lock.lockInterruptibly();
        try {
            while (count == items.length) {
                notFull.await();
            }
            enqueue(value);
        } finally {
            lock.unlock();
        }
    }

    public boolean offer(T value, long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(value, "value");
        long nanos = unit.toNanos(timeout);
        lock.lockInterruptibly();
        try {
            while (count == items.length) {
                if (nanos <= 0L) {
                    return false;
                }
                nanos = notFull.awaitNanos(nanos);
            }
            enqueue(value);
            return true;
        } finally {
            lock.unlock();
        }
    }

    public T take() throws InterruptedException {
        lock.lockInterruptibly();
        try {
            while (count == 0) {
                notEmpty.await();
            }
            return dequeue();
        } finally {
            lock.unlock();
        }
    }

    /** Returns the oldest element, or {@code null} if none arrived within the timeout. */
    public T poll(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        lock.lockInterruptibly();
        try {
            while (count == 0) {
                if (nanos <= 0L) {
                    return null;
                }
                nanos = notEmpty.awaitNanos(nanos);
            }
            return dequeue();
        } finally {
            lock.unlock();
        }
    }

    public int size() {
        lock.lock();
        try {
            return count;
        } finally {
            lock.unlock();
        }
    }

    /** Largest {@code count} ever observed inside a critical section. */
    public int highWaterMark() {
        lock.lock();
        try {
            return highWaterMark;
        } finally {
            lock.unlock();
        }
    }

    private void enqueue(T value) {
        items[(head + count) % items.length] = value;
        count++;
        highWaterMark = Math.max(highWaterMark, count);
        notEmpty.signal();
    }

    @SuppressWarnings("unchecked")
    private T dequeue() {
        T value = (T) items[head];
        items[head] = null;
        head = (head + 1) % items.length;
        count--;
        notFull.signal();
        return value;
    }
}
