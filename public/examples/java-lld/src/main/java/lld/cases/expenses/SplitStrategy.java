package lld.cases.expenses;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Turns one total, in minor units, into per-member shares that sum exactly to the total. Every strategy is a pure
 * function of its inputs: the same input always gives the same shares, regardless of the order participants were listed.
 *
 * <p>Rounding rule (largest remainder, deterministic): each member first gets the floor of an exact proportional share;
 * the units left over go one each to the members with the largest fractional remainder, ties broken by ascending member
 * id. Thread safety: implementations are immutable.
 */
public sealed interface SplitStrategy {
    /** Shares keyed by member id, in ascending id order. Values are non-negative and sum to {@code total}. */
    Map<String, Long> allocate(long total);

    /** Everyone listed pays an equal share; the remainder units go to the lowest ids. */
    record Equal(List<String> participants) implements SplitStrategy {
        public Equal {
            participants = List.copyOf(participants);
            requireDistinctIds(participants);
        }

        @Override
        public Map<String, Long> allocate(long total) {
            Map<String, Long> weights = new TreeMap<>();
            participants.forEach(id -> weights.put(id, 1L));
            return proportional(total, weights, participants.size());
        }
    }

    /** Each member's amount is stated by the caller; the amounts must add up to the total. */
    record Exact(Map<String, Long> amounts) implements SplitStrategy {
        public Exact {
            amounts = Map.copyOf(amounts);
            requireDistinctIds(amounts.keySet());
        }

        @Override
        public Map<String, Long> allocate(long total) {
            long sum = 0;
            for (Map.Entry<String, Long> entry : amounts.entrySet()) {
                if (entry.getValue() < 0) {
                    throw new IllegalArgumentException("negative amount for " + entry.getKey());
                }
                sum = Math.addExact(sum, entry.getValue());
            }
            if (sum != total) {
                throw new IllegalArgumentException("exact amounts sum to " + sum + " but the total is " + total);
            }
            return new TreeMap<>(amounts);
        }
    }

    /** Percentages in basis points (1 percent = 100); they must add up to 10 000. */
    record Percent(Map<String, Integer> basisPoints) implements SplitStrategy {
        public static final int WHOLE = 10_000;

        public Percent {
            basisPoints = Map.copyOf(basisPoints);
            requireDistinctIds(basisPoints.keySet());
            long sum = 0;
            for (Map.Entry<String, Integer> entry : basisPoints.entrySet()) {
                if (entry.getValue() < 0) {
                    throw new IllegalArgumentException("negative percentage for " + entry.getKey());
                }
                sum += entry.getValue();
            }
            if (sum != WHOLE) {
                throw new IllegalArgumentException("percentages must sum to 10000 basis points, got " + sum);
            }
        }

        @Override
        public Map<String, Long> allocate(long total) {
            Map<String, Long> weights = new TreeMap<>();
            basisPoints.forEach((id, bp) -> weights.put(id, (long) bp));
            return proportional(total, weights, WHOLE);
        }
    }

    private static void requireDistinctIds(java.util.Collection<String> ids) {
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("a split needs at least one participant");
        }
        Set<String> seen = new HashSet<>();
        for (String id : ids) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("member ids must be non-blank");
            }
            if (!seen.add(id)) {
                throw new IllegalArgumentException("duplicate participant: " + id);
            }
        }
    }

    /**
     * Largest-remainder allocation of {@code total} by integer weights over {@code denominator}. Throws
     * {@link ArithmeticException} if {@code total * weight} overflows a long rather than returning a wrong split.
     */
    private static Map<String, Long> proportional(long total, Map<String, Long> weights, long denominator) {
        if (total <= 0) {
            throw new IllegalArgumentException("total must be positive: " + total);
        }
        record Slot(String id, long floor, long remainder) { }
        List<Slot> slots = new ArrayList<>();
        long assigned = 0;
        for (Map.Entry<String, Long> entry : weights.entrySet()) {
            long scaled = Math.multiplyExact(total, entry.getValue());
            long floor = scaled / denominator;
            slots.add(new Slot(entry.getKey(), floor, scaled % denominator));
            assigned += floor;
        }
        long leftover = total - assigned;
        List<Slot> byPriority = new ArrayList<>(slots);
        byPriority.sort(Comparator.comparingLong(Slot::remainder).reversed().thenComparing(Slot::id));
        Set<String> bonus = new HashSet<>();
        for (int i = 0; i < leftover; i++) {
            bonus.add(byPriority.get(i).id());
        }
        Map<String, Long> shares = new TreeMap<>();
        for (Slot slot : slots) {
            shares.put(slot.id(), slot.floor() + (bonus.contains(slot.id()) ? 1 : 0));
        }
        return shares;
    }
}
