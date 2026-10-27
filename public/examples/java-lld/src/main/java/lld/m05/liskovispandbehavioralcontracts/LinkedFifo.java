package lld.m05.liskovispandbehavioralcontracts;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Optional;

/** The same contract implemented on top of {@link ArrayDeque}; used to show two valid subtypes. */
public final class LinkedFifo<E> implements Fifo<E> {
    private final ArrayDeque<E> items = new ArrayDeque<>();
    private final int capacity;

    public LinkedFifo(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
    }

    @Override
    public boolean offer(E element) {
        Objects.requireNonNull(element, "element");
        if (items.size() == capacity) {
            return false;
        }
        items.addLast(element);
        return true;
    }

    @Override
    public Optional<E> poll() {
        return Optional.ofNullable(items.pollFirst());
    }

    @Override
    public int size() {
        return items.size();
    }

    @Override
    public int capacity() {
        return capacity;
    }
}
