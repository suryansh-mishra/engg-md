package lld.m05.liskovispandbehavioralcontracts.demo;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Optional;
import lld.m05.liskovispandbehavioralcontracts.Fifo;

/** Violates the postcondition of offer: when full it silently drops the oldest and still says true. */
public final class LossyFifo<E> implements Fifo<E> {
    private final ArrayDeque<E> items = new ArrayDeque<>();
    private final int capacity;

    public LossyFifo(int capacity) {
        this.capacity = capacity;
    }

    @Override
    public boolean offer(E element) {
        Objects.requireNonNull(element, "element");
        if (items.size() == capacity) {
            items.pollFirst();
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
