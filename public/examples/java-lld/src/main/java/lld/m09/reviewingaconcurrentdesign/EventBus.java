package lld.m09.reviewingaconcurrentdesign;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel.Level;

/**
 * An in-process event bus that never calls a listener while holding a lock.
 *
 * <p>Listeners live in a {@link CopyOnWriteArrayList}: {@code subscribe} copies the array under
 * the list's internal lock, and {@code publish} iterates a snapshot with no lock at all. A slow
 * or blocked listener therefore delays only its own publisher; it cannot block subscribers or
 * other publishers. A listener that throws is isolated, so the remaining listeners still run
 * and the first failure is reported to the caller after all have been tried.
 *
 * <p>Thread safety: thread-safe. Listeners run on the publishing thread and must be thread-safe
 * themselves if the bus is published to from several threads.
 */
@SafetyLevel(Level.THREAD_SAFE)
public final class EventBus<E> {
    private final List<Consumer<E>> listeners = new CopyOnWriteArrayList<>();

    public void subscribe(Consumer<E> listener) {
        listeners.add(listener);
    }

    public void publish(E event) {
        RuntimeException first = null;
        for (Consumer<E> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                if (first == null) {
                    first = e;
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
