package lld.m05.observerandeventlisteners;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Subscriber with a lifetime: it owns its subscription and releases it on close. */
public final class LowStockAlert implements AutoCloseable {
    private final int threshold;
    private final Subscription subscription;
    private final List<String> alerts = Collections.synchronizedList(new ArrayList<>());

    public LowStockAlert(EventBus<StockChanged> bus, int threshold) {
        this.threshold = threshold;
        this.subscription = Objects.requireNonNull(bus, "bus").subscribe(this::onStock);
    }

    private void onStock(StockChanged e) {
        if (e.onHand() <= threshold && e.previous() > threshold) {
            alerts.add(e.sku() + " low: " + e.onHand());
        }
    }

    public List<String> alerts() {
        synchronized (alerts) {
            return List.copyOf(alerts);
        }
    }

    @Override
    public void close() {
        subscription.cancel();
    }
}
