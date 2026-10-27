package lld.m09.reviewingaconcurrentdesign.demo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel.Level;

/**
 * Broken on purpose: calls listeners while holding the bus monitor, so a slow listener blocks
 * every subscriber and every other publisher, and a listener that waits for a thread that needs
 * the monitor deadlocks.
 */
@SafetyLevel(Level.NOT_THREAD_SAFE)
public final class LockedEventBus<E> {
    private final List<Consumer<E>> listeners = new ArrayList<>();

    public synchronized void subscribe(Consumer<E> listener) {
        listeners.add(listener);
    }

    public synchronized void publish(E event) {
        for (Consumer<E> listener : listeners) {
            listener.accept(event);
        }
    }
}
