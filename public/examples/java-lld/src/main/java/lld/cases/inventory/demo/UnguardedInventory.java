package lld.cases.inventory.demo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * DELIBERATELY BROKEN teaching demo: check-then-act without a guard. Every access is individually atomic (no data
 * race), yet the pair "check available, then decrement" is not, so two callers can both pass the check for the last
 * unit. The hook marks the exact point where the interleaving is forced in tests. Never use outside the lesson.
 */
public final class UnguardedInventory {
    private final ConcurrentMap<String, AtomicInteger> available = new ConcurrentHashMap<>();

    public void stock(String sku, int quantity) {
        available.put(sku, new AtomicInteger(quantity));
    }

    public boolean reserve(String sku, int quantity, Runnable betweenCheckAndAct) {
        AtomicInteger counter = available.get(sku);
        if (counter.get() < quantity) {
            return false;
        }
        betweenCheckAndAct.run();
        counter.addAndGet(-quantity);
        return true;
    }

    public int available(String sku) {
        return available.get(sku).get();
    }
}
