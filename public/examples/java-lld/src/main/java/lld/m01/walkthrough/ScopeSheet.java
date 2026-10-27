package lld.m01.walkthrough;

import java.util.List;
import java.util.Objects;

/**
 * Stage 1 artifact of the walkthrough: a bounded scope. At most six requirements and at least
 * three explicit non-goals, so a 45-minute design cannot silently grow.
 *
 * <p>Immutable; safe to share between threads.
 */
public record ScopeSheet(List<String> requirements, List<String> nonGoals, List<String> assumptions) {

    public static final int MAX_REQUIREMENTS = 6;
    public static final int MIN_NON_GOALS = 3;

    public ScopeSheet {
        requirements = copyWithoutBlanks("requirements", requirements);
        nonGoals = copyWithoutBlanks("nonGoals", nonGoals);
        assumptions = copyWithoutBlanks("assumptions", assumptions);
        if (requirements.isEmpty() || requirements.size() > MAX_REQUIREMENTS) {
            throw new IllegalArgumentException(
                    "need 1.." + MAX_REQUIREMENTS + " requirements but got " + requirements.size());
        }
        if (nonGoals.size() < MIN_NON_GOALS) {
            throw new IllegalArgumentException(
                    "need at least " + MIN_NON_GOALS + " non-goals but got " + nonGoals.size());
        }
    }

    private static List<String> copyWithoutBlanks(String name, List<String> items) {
        Objects.requireNonNull(items, name);
        for (String item : items) {
            if (item == null || item.isBlank()) {
                throw new IllegalArgumentException(name + " must not contain null or blank entries");
            }
        }
        return List.copyOf(items);
    }
}
