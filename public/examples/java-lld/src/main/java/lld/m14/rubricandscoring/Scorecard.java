package lld.m14.rubricandscoring;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * One scored attempt: a 0-4 score for each of the seven dimensions, any fatal faults, and whether
 * the candidate stated the production boundary without being asked.
 */
public record Scorecard(Map<Dimension, Integer> scores, Set<FatalFault> faults, boolean unpromptedProductionBoundary) {

    public Scorecard {
        for (Dimension d : Dimension.values()) {
            Integer score = scores.get(d);
            if (score == null) {
                throw new IllegalArgumentException("missing score for " + d);
            }
            if (score < 0 || score > 4) {
                throw new IllegalArgumentException(d + " score out of range 0..4: " + score);
            }
        }
        scores = Map.copyOf(scores);
        faults = Set.copyOf(faults);
    }

    /** Convenience for tests and worksheets: scores in {@link Dimension} declaration order. */
    public static Scorecard of(boolean unpromptedBoundary, Set<FatalFault> faults, int... inOrder) {
        Dimension[] dims = Dimension.values();
        if (inOrder.length != dims.length) {
            throw new IllegalArgumentException("expected " + dims.length + " scores");
        }
        Map<Dimension, Integer> map = new EnumMap<>(Dimension.class);
        for (int i = 0; i < dims.length; i++) {
            map.put(dims[i], inOrder[i]);
        }
        return new Scorecard(map, faults, unpromptedBoundary);
    }

    public static Scorecard of(int... inOrder) {
        return of(false, EnumSet.noneOf(FatalFault.class), inOrder);
    }

    /** Sum of the seven scores; means are compared in integers so no rounding or float enters. */
    public int total() {
        return scores.values().stream().mapToInt(Integer::intValue).sum();
    }
}
