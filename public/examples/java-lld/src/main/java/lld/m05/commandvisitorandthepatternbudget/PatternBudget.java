package lld.m05.commandvisitorandthepatternbudget;

import java.util.Objects;

/**
 * A written-down checklist, not an oracle. It forces the questions "what change does this pattern absorb?",
 * "does that change exist today?" and "is there a simpler tool?" to be answered before a pattern is adopted.
 */
public final class PatternBudget {
    private PatternBudget() {
    }

    public enum Verdict { ADOPT, REJECT }

    public record Proposal(
            String design,
            String pattern,
            String changeAbsorbed,
            int variantsToday,
            String simplerAlternative) {
        public Proposal {
            Objects.requireNonNull(design, "design");
            Objects.requireNonNull(pattern, "pattern");
            Objects.requireNonNull(changeAbsorbed, "changeAbsorbed");
            Objects.requireNonNull(simplerAlternative, "simplerAlternative");
            if (variantsToday < 0) {
                throw new IllegalArgumentException("variantsToday must not be negative");
            }
        }
    }

    public record Decision(Verdict verdict, String reason) {
    }

    public static Decision decide(Proposal p) {
        if (p.changeAbsorbed().isBlank()) {
            return new Decision(Verdict.REJECT, "no change named: a pattern with nothing to absorb is only indirection");
        }
        if (!p.simplerAlternative().isBlank()) {
            return new Decision(Verdict.REJECT, "simpler tool: " + p.simplerAlternative());
        }
        if (p.variantsToday() < 2) {
            return new Decision(Verdict.REJECT,
                    "only " + p.variantsToday() + " variant today: wait for the second before adding " + p.pattern());
        }
        return new Decision(Verdict.ADOPT, p.pattern() + " absorbs: " + p.changeAbsorbed());
    }
}
