package lld.m05.observerandeventlisteners;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.m05.observerandeventlisteners.demo.LeakyDashboard;
import lld.m05.observerandeventlisteners.demo.NaiveBus;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class ObserverTest {
    private static final StockChanged EVENT = new StockChanged("pen", 5, 4);

    @Test
    void deliversInSubscriptionOrder() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        List<String> seen = new ArrayList<>();
        bus.subscribe(e -> seen.add("a"));
        bus.subscribe(e -> seen.add("b"));
        bus.subscribe(e -> seen.add("c"));
        Delivery<StockChanged> d = bus.publish(EVENT);
        assertEquals(List.of("a", "b", "c"), seen);
        assertEquals(3, d.delivered());
        assertTrue(d.allSucceeded());
    }

    @Test
    void failingListenerDoesNotBlockOthersAndIsReported() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        List<String> seen = new ArrayList<>();
        bus.subscribe(e -> seen.add("a"));
        bus.subscribe(e -> {
            throw new IllegalStateException("boom");
        });
        bus.subscribe(e -> seen.add("c"));
        Delivery<StockChanged> d = bus.publish(EVENT);
        assertEquals(List.of("a", "c"), seen);
        assertEquals(2, d.delivered());
        assertEquals(1, d.failures().size());
        assertEquals("boom", d.failures().get(0).cause().getMessage());
        assertEquals(EVENT, d.failures().get(0).event());
    }

    @Test
    void errorsAreNotCaught() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        bus.subscribe(e -> {
            throw new AssertionError("not a RuntimeException");
        });
        assertThrows(AssertionError.class, () -> bus.publish(EVENT));
    }

    @Test
    void naiveBusStopsAtFirstFailureAndSkipsTheRest() {
        NaiveBus<StockChanged> bus = new NaiveBus<>();
        List<String> seen = new ArrayList<>();
        bus.subscribe(e -> seen.add("a"));
        bus.subscribe(e -> {
            throw new IllegalStateException("boom");
        });
        bus.subscribe(e -> seen.add("c"));
        assertThrows(IllegalStateException.class, () -> bus.publish(EVENT));
        assertEquals(List.of("a"), seen);
    }

    @Test
    void selfUnsubscribeDuringPublishIsSafe() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        List<String> seen = new ArrayList<>();
        Subscription[] once = new Subscription[1];
        once[0] = bus.subscribe(e -> {
            seen.add("once");
            once[0].cancel();
        });
        bus.subscribe(e -> seen.add("b"));
        bus.subscribe(e -> seen.add("c"));
        bus.publish(EVENT);
        bus.publish(EVENT);
        assertEquals(List.of("once", "b", "c", "b", "c"), seen);
        assertEquals(2, bus.subscriberCount());
        assertFalse(once[0].isActive());
    }

    @Test
    void naiveBusFailsWhenAListenerUnsubscribesItselfMidPublish() {
        NaiveBus<StockChanged> bus = new NaiveBus<>();
        List<java.util.function.Consumer<StockChanged>> self = new ArrayList<>();
        java.util.function.Consumer<StockChanged> once = e -> bus.unsubscribe(self.get(0));
        self.add(once);
        bus.subscribe(once);
        bus.subscribe(e -> { });
        bus.subscribe(e -> { });
        assertThrows(ConcurrentModificationException.class, () -> bus.publish(EVENT));
    }

    @Test
    void listenerAddedDuringPublishMissesThisEventButGetsTheNext() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        AtomicInteger late = new AtomicInteger();
        boolean[] added = {false};
        bus.subscribe(e -> {
            if (!added[0]) {
                added[0] = true;
                bus.subscribe(x -> late.incrementAndGet());
            }
        });
        bus.publish(EVENT);
        assertEquals(0, late.get());
        bus.publish(EVENT);
        assertEquals(1, late.get());
    }

    @Test
    void listenerCancelledBeforeItsTurnIsSkipped() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        AtomicInteger c = new AtomicInteger();
        Subscription[] victim = new Subscription[1];
        bus.subscribe(e -> victim[0].cancel());
        victim[0] = bus.subscribe(e -> c.incrementAndGet());
        Delivery<StockChanged> d = bus.publish(EVENT);
        assertEquals(0, c.get());
        assertEquals(1, d.delivered());
    }

    @Test
    void cancelIsIdempotent() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        Subscription s = bus.subscribe(e -> { });
        s.cancel();
        s.close();
        assertEquals(0, bus.subscriberCount());
        assertFalse(s.isActive());
    }

    @Test
    void reentrantPublishIsBoundedByDepth() {
        EventBus<StockChanged> bus = new EventBus<>(3);
        AtomicInteger calls = new AtomicInteger();
        bus.subscribe(e -> {
            calls.incrementAndGet();
            Delivery<StockChanged> inner = bus.publish(e);
            if (!inner.allSucceeded()) {
                throw new IllegalStateException("nested failure", inner.failures().get(0).cause());
            }
        });
        Delivery<StockChanged> outer = bus.publish(EVENT);
        assertEquals(3, calls.get());
        assertEquals(1, outer.failures().size());
        Throwable root = outer.failures().get(0).cause();
        while (root.getCause() != null) {
            root = root.getCause();
        }
        assertTrue(root.getMessage().contains("deeper than 3"));
        Delivery<StockChanged> again = bus.publish(EVENT);
        assertEquals(1, again.failures().size());
    }

    @Test
    void inventoryPublishesAfterStateChangeSoListenersSeeTheNewLevel() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        Inventory inv = new Inventory(bus);
        List<Integer> observed = new ArrayList<>();
        bus.subscribe(e -> observed.add(inv.onHand(e.sku())));
        try (LowStockAlert alert = new LowStockAlert(bus, 2)) {
            inv.adjust("pen", 5);
            inv.adjust("pen", -2);
            inv.adjust("pen", -1);
            inv.adjust("pen", -1);
            assertEquals(List.of(5, 3, 2, 1), observed);
            assertEquals(List.of("pen low: 2"), alert.alerts());
        }
        assertThrows(IllegalArgumentException.class, () -> inv.adjust("pen", -5));
        assertEquals(1, inv.onHand("pen"));
    }

    @Test
    void closingAnOwnerStopsItsDeliveryButALeakyOwnerKeepsReceiving() {
        EventBus<StockChanged> bus = new EventBus<>(4);
        Inventory inv = new Inventory(bus);
        LeakyDashboard leaky = new LeakyDashboard(bus);
        LowStockAlert alert = new LowStockAlert(bus, 10);
        assertEquals(2, bus.subscriberCount());
        inv.adjust("pen", 20);
        alert.close();
        inv.adjust("pen", -15);
        assertEquals(1, bus.subscriberCount());
        assertEquals(2, leaky.updates());
        assertTrue(alert.alerts().isEmpty());
    }

    @RepeatedTest(50)
    void concurrentPublishersWithChurningSubscribersLoseNoEventForStableListeners() throws Exception {
        EventBus<StockChanged> bus = new EventBus<>(4);
        AtomicInteger stable = new AtomicInteger();
        bus.subscribe(e -> stable.incrementAndGet());
        int publishers = 4;
        int perPublisher = 200;
        ExecutorService pool = Executors.newFixedThreadPool(publishers + 1);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int p = 0; p < publishers; p++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perPublisher; i++) {
                        bus.publish(EVENT);
                    }
                    return null;
                }));
            }
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < 200; i++) {
                    bus.subscribe(e -> { }).cancel();
                }
                return null;
            }));
            start.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(publishers * perPublisher, stable.get());
        assertEquals(1, bus.subscriberCount());
    }
}
