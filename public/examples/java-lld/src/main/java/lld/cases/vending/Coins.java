package lld.cases.vending;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * Immutable multiset of coins. Counts are always positive; a denomination with count zero is absent,
 * so equal multisets are always {@code equals}.
 */
public record Coins(Map<Coin, Integer> counts) {
    private static final Coins EMPTY = new Coins(Map.of());

    public Coins {
        TreeMap<Coin, Integer> copy = new TreeMap<>();
        for (Map.Entry<Coin, Integer> entry : counts.entrySet()) {
            int count = entry.getValue();
            if (count < 0) {
                throw new IllegalArgumentException("negative count for " + entry.getKey());
            }
            if (count > 0) {
                copy.put(entry.getKey(), count);
            }
        }
        counts = Collections.unmodifiableSortedMap(copy);
    }

    public static Coins empty() {
        return EMPTY;
    }

    public static Coins of(Coin coin, int count) {
        return new Coins(Map.of(coin, count));
    }

    public int count(Coin coin) {
        return counts.getOrDefault(coin, 0);
    }

    public long value() {
        long total = 0;
        for (Map.Entry<Coin, Integer> entry : counts.entrySet()) {
            total = Math.addExact(total, Math.multiplyExact((long) entry.getKey().cents(), entry.getValue()));
        }
        return total;
    }

    public int size() {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    public boolean isEmpty() {
        return counts.isEmpty();
    }

    public Coins plus(Coin coin) {
        return plus(of(coin, 1));
    }

    public Coins plus(Coins other) {
        TreeMap<Coin, Integer> sum = new TreeMap<>(counts);
        other.counts.forEach((coin, count) -> sum.merge(coin, count, Integer::sum));
        return new Coins(sum);
    }

    /** @throws IllegalArgumentException if {@code other} is not a sub-multiset of this */
    public Coins minus(Coins other) {
        TreeMap<Coin, Integer> difference = new TreeMap<>(counts);
        other.counts.forEach((coin, count) -> {
            int remaining = difference.getOrDefault(coin, 0) - count;
            if (remaining < 0) {
                throw new IllegalArgumentException("not enough " + coin + " coins");
            }
            difference.put(coin, remaining);
        });
        return new Coins(difference);
    }

    @Override
    public String toString() {
        return counts.toString();
    }
}
