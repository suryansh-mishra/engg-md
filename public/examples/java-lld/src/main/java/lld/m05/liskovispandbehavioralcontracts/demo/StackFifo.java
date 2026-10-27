package lld.m05.liskovispandbehavioralcontracts.demo;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Optional;
import lld.m05.liskovispandbehavioralcontracts.Fifo;

/** Same method signatures as a Fifo, wrong behavior: it hands back the newest element first. */
public final class StackFifo<E> implements Fifo<E> {
    private final ArrayDeque<E> items = new ArrayDeque<>();
    private final int capacity;

    public StackFifo(int capacity) {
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
        return Optional.ofNullable(items.pollLast());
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
