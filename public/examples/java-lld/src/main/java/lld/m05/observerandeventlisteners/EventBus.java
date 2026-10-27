package lld.m05.observerandeventlisteners;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Synchronous publisher. Contract:
 * <ul>
 * <li>Listeners run on the publishing thread, in subscription order.</li>
 * <li>A listener that throws a RuntimeException is recorded in the returned {@link Delivery}; the rest still run.
 * Errors (for example OutOfMemoryError) are not caught.</li>
 * <li>The set of listeners is a snapshot taken when publish starts: a listener added during delivery misses this
 * event; a listener cancelled before its turn is skipped.</li>
 * <li>Re-entrant publish from a listener is allowed up to {@code maxDepth} nested calls per thread.</li>
 * </ul>
 */
public final class EventBus<E> {
    private final CopyOnWriteArrayList<Registration> registrations = new CopyOnWriteArrayList<>();
    private final ThreadLocal<int[]> depth = ThreadLocal.withInitial(() -> new int[1]);
    private final int maxDepth;

    public EventBus(int maxDepth) {
        if (maxDepth < 1) {
            throw new IllegalArgumentException("maxDepth must be at least 1");
        }
        this.maxDepth = maxDepth;
    }

    public Subscription subscribe(Listener<E> listener) {
        Registration r = new Registration(Objects.requireNonNull(listener, "listener"));
        registrations.add(r);
        return r;
    }

    public int subscriberCount() {
        return registrations.size();
    }

    public Delivery<E> publish(E event) {
        Objects.requireNonNull(event, "event");
        int[] d = depth.get();
        if (d[0] >= maxDepth) {
            throw new IllegalStateException("re-entrant publish deeper than " + maxDepth);
        }
        d[0]++;
        try {
            List<ListenerFailure<E>> failures = new ArrayList<>();
            int delivered = 0;
            for (Registration r : registrations) {
                if (!r.active.get()) {
                    continue;
                }
                try {
                    r.listener.onEvent(event);
                    delivered++;
                } catch (RuntimeException e) {
                    failures.add(new ListenerFailure<>(r.listener, event, e));
                }
            }
            return new Delivery<>(delivered, failures);
        } finally {
            d[0]--;
        }
    }

    private final class Registration implements Subscription {
        private final Listener<E> listener;
        private final AtomicBoolean active = new AtomicBoolean(true);

        private Registration(Listener<E> listener) {
            this.listener = listener;
        }

        @Override
        public void cancel() {
            if (active.compareAndSet(true, false)) {
                registrations.remove(this);
            }
        }

        @Override
        public boolean isActive() {
            return active.get();
        }
    }
}
