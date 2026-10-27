package lld.m04.fromrequirementstoamodel;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A scope sheet states what a design will do and, just as importantly, what it will not do.
 *
 * <p>Invariant: 1..6 distinct non-blank requirements, at least 3 distinct non-blank non-goals,
 * and no sentence appears on both lists. Immutable; safe to share between threads.
 */
public record ScopeSheet(List<String> requirements, List<String> nonGoals) {

    public static final int MAX_REQUIREMENTS = 6;
    public static final int MIN_NON_GOALS = 3;

    public ScopeSheet {
        requirements = List.copyOf(requirements);
        nonGoals = List.copyOf(nonGoals);
        if (requirements.isEmpty() || requirements.size() > MAX_REQUIREMENTS) {
            throw new IllegalArgumentException(
                    "a scope sheet needs 1.." + MAX_REQUIREMENTS + " requirements, got " + requirements.size());
        }
        if (nonGoals.size() < MIN_NON_GOALS) {
            throw new IllegalArgumentException(
                    "a scope sheet needs at least " + MIN_NON_GOALS + " non-goals, got " + nonGoals.size());
        }
        requireDistinctNonBlank(requirements, "requirement");
        requireDistinctNonBlank(nonGoals, "non-goal");
        Set<String> overlap = new HashSet<>(requirements);
        overlap.retainAll(nonGoals);
        if (!overlap.isEmpty()) {
            throw new IllegalArgumentException("listed as both requirement and non-goal: " + overlap);
        }
    }

    private static void requireDistinctNonBlank(List<String> items, String kind) {
        Set<String> seen = new HashSet<>();
        for (String item : items) {
            if (item.isBlank()) {
                throw new IllegalArgumentException("blank " + kind);
            }
            if (!seen.add(item.strip())) {
                throw new IllegalArgumentException("duplicate " + kind + ": " + item);
            }
        }
    }
}
