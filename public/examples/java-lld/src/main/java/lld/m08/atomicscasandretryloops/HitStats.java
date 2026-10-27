package lld.m08.atomicscasandretryloops;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Per-key hit statistics on {@link LongAdder}.
 *
 * <p>{@code increment} spreads contended updates over internal cells, which is why
 * {@code LongAdder} suits statistics. {@code sum()} adds the cells without stopping writers, so
 * while writers run it is NOT an atomic snapshot and must not drive a decision that needs an exact
 * value; once the writers are known to have finished (for example after joins) it is exact.
 *
 * <p>Thread safety: thread-safe. The key-to-adder map uses {@code computeIfAbsent} with a
 * constructor-only function, which respects the ConcurrentHashMap rule that the function be short
 * and not touch the map.
 */
public final class HitStats {
    private final Map<String, LongAdder> hits = new ConcurrentHashMap<>();

    public void hit(String key) {
        hits.computeIfAbsent(key, k -> new LongAdder()).increment();
    }

    public long sum(String key) {
        LongAdder adder = hits.get(key);
        return adder == null ? 0L : adder.sum();
    }
}
