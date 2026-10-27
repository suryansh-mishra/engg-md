package lld.m05.liskovispandbehavioralcontracts;

import java.util.Objects;
import java.util.Optional;

/** Fixed array used as a ring: head index plus count, wrapping on both ends. */
public final class ArrayRingFifo<E> implements Fifo<E> {
    private final Object[] ring;
    private int head;
    private int size;

    public ArrayRingFifo(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.ring = new Object[capacity];
    }

    @Override
    public boolean offer(E element) {
        Objects.requireNonNull(element, "element");
        if (size == ring.length) {
            return false;
        }
        ring[(head + size) % ring.length] = element;
        size++;
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<E> poll() {
        if (size == 0) {
            return Optional.empty();
        }
        E oldest = (E) ring[head];
        ring[head] = null;
        head = (head + 1) % ring.length;
        size--;
        return Optional.of(oldest);
    }

    @Override
    public int size() {
        return size;
    }

    @Override
    public int capacity() {
        return ring.length;
    }
}
