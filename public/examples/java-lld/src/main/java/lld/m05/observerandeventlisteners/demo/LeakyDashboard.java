package lld.m05.observerandeventlisteners.demo;

import java.util.concurrent.atomic.AtomicInteger;
import lld.m05.observerandeventlisteners.EventBus;
import lld.m05.observerandeventlisteners.StockChanged;

/** Subscribes in its constructor and has no way to stop: the long-lived bus keeps it reachable and running. */
public final class LeakyDashboard {
    private final AtomicInteger updates = new AtomicInteger();

    public LeakyDashboard(EventBus<StockChanged> bus) {
        bus.subscribe(e -> updates.incrementAndGet());
    }

    public int updates() {
        return updates.get();
    }
}
