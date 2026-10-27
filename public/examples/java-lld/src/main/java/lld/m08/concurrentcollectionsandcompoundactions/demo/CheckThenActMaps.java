package lld.m08.concurrentcollectionsandcompoundactions.demo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Broken on purpose: every individual call on the concurrent map is thread-safe, and the two
 * compound sequences below are not atomic.
 *
 * <p>Thread safety: NOT atomic for {@link #increment(String)} and {@link #getOrCreate}.
 */
public final class CheckThenActMaps {
    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    private final Map<String, Object> registry = new ConcurrentHashMap<>();
    private final Runnable betweenCheckAndAct;

    public CheckThenActMaps(Runnable betweenCheckAndAct) {
        this.betweenCheckAndAct = betweenCheckAndAct;
    }

    public void increment(String key) {
        Integer current = counts.get(key);
        betweenCheckAndAct.run();
        counts.put(key, current == null ? 1 : current + 1);
    }

    public int count(String key) {
        return counts.getOrDefault(key, 0);
    }

    public Object getOrCreate(String key, Function<String, Object> factory) {
        Object existing = registry.get(key);
        if (existing != null) {
            return existing;
        }
        Object created = factory.apply(key);
        betweenCheckAndAct.run();
        registry.put(key, created);
        return created;
    }
}
