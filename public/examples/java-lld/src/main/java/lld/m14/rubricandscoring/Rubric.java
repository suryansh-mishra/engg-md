package lld.m14.rubricandscoring;

import java.util.ArrayList;
import java.util.List;

/**
 * Applies the pass and senior-bar rules. The mean is never computed as a floating-point number:
 * {@code mean >= 3.0} is {@code total >= 21} and {@code mean >= 3.3} is {@code total * 10 >= 231},
 * which for seven integer scores first holds at 24.
 */
public final class Rubric {

    public static final int DIMENSIONS = Dimension.values().length;
    public static final int FATAL_CAP = 2;

    private Rubric() {}

    public record Verdict(boolean passes, boolean seniorBar, List<String> reasons) {
        public Verdict {
            reasons = List.copyOf(reasons);
        }
    }

    /** Total after applying the cap: a fatal fault limits the mean, hence the total, to 2 x 7. */
    public static int effectiveTotal(Scorecard card) {
        int total = card.total();
        return card.faults().isEmpty() ? total : Math.min(total, FATAL_CAP * DIMENSIONS);
    }

    public static boolean meanAtLeast(int total, int tenthsThreshold) {
        return total * 10 >= tenthsThreshold * DIMENSIONS;
    }

    public static Verdict evaluate(Scorecard card) {
        List<String> reasons = new ArrayList<>();
        int total = effectiveTotal(card);
        if (!card.faults().isEmpty()) {
            reasons.add("fatal fault caps the mean at 2.0: " + card.faults());
        }
        if (!meanAtLeast(total, 30)) {
            reasons.add("mean below 3.0 (total " + total + " of " + (4 * DIMENSIONS) + ")");
        }
        for (Dimension d : Dimension.values()) {
            int score = card.scores().get(d);
            if (score < 2) {
                reasons.add(d.title() + " scored " + score + ", below the floor of 2");
            }
            if (d.critical() && score < 3) {
                reasons.add(d.title() + " is critical and scored " + score + ", below 3");
            }
        }
        boolean passes = reasons.isEmpty();
        boolean senior = passes && meanAtLeast(total, 33) && card.unpromptedProductionBoundary();
        if (passes && !senior) {
            reasons.add(meanAtLeast(total, 33)
                    ? "senior bar needs an unprompted production-boundary statement"
                    : "senior bar needs mean 3.3 or better");
        }
        return new Verdict(passes, senior, reasons);
    }
}
