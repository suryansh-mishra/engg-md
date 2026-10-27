package lld.m05.observerandeventlisteners;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Publisher. State changes under the lock; the event is published after the lock is released. */
public final class Inventory {
    private final Map<String, Integer> stock = new HashMap<>();
    private final EventBus<StockChanged> bus;

    public Inventory(EventBus<StockChanged> bus) {
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    public Delivery<StockChanged> adjust(String sku, int delta) {
        StockChanged event;
        synchronized (this) {
            int previous = stock.getOrDefault(sku, 0);
            int next = previous + delta;
            if (next < 0) {
                throw new IllegalArgumentException("stock for " + sku + " would be " + next);
            }
            stock.put(sku, next);
            event = new StockChanged(sku, previous, next);
        }
        return bus.publish(event);
    }

    public synchronized int onHand(String sku) {
        return stock.getOrDefault(sku, 0);
    }
}
