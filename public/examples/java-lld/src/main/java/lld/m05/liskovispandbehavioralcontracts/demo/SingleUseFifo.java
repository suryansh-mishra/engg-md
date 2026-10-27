package lld.m05.liskovispandbehavioralcontracts.demo;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Optional;
import lld.m05.liskovispandbehavioralcontracts.Fifo;

/** Strengthens the precondition of offer: after the first poll it refuses all further offers. */
public final class SingleUseFifo<E> implements Fifo<E> {
    private final ArrayDeque<E> items = new ArrayDeque<>();
    private final int capacity;
    private boolean drained;

    public SingleUseFifo(int capacity) {
        this.capacity = capacity;
    }

    @Override
    public boolean offer(E element) {
        Objects.requireNonNull(element, "element");
        if (drained) {
            throw new IllegalStateException("offer after poll is not supported");
        }
        if (items.size() == capacity) {
            return false;
        }
        items.addLast(element);
        return true;
    }

    @Override
    public Optional<E> poll() {
        drained = true;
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
