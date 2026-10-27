package lld.m05.adapterandfacadeatboundaries;

import java.util.HashMap;
import java.util.Map;

public final class InMemoryStock implements Stock {
    private final Map<String, Integer> onHand = new HashMap<>();

    public synchronized void put(String sku, int quantity) {
        onHand.put(sku, quantity);
    }

    public synchronized int available(String sku) {
        return onHand.getOrDefault(sku, 0);
    }

    @Override
    public synchronized boolean reserve(String sku, int quantity) {
        int have = onHand.getOrDefault(sku, 0);
        if (have < quantity) {
            return false;
        }
        onHand.put(sku, have - quantity);
        return true;
    }

    @Override
    public synchronized void release(String sku, int quantity) {
        onHand.merge(sku, quantity, Integer::sum);
    }
}
