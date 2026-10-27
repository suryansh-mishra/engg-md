package lld.m05.observerandeventlisteners.demo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** The version most people write first: plain list, for-each, no isolation, no handle to unsubscribe. */
public final class NaiveBus<E> {
    private final List<Consumer<E>> listeners = new ArrayList<>();

    public void subscribe(Consumer<E> listener) {
        listeners.add(listener);
    }

    public void unsubscribe(Consumer<E> listener) {
        listeners.remove(listener);
    }

    public int subscriberCount() {
        return listeners.size();
    }

    public void publish(E event) {
        for (Consumer<E> l : listeners) {
            l.accept(event);
        }
    }
}
