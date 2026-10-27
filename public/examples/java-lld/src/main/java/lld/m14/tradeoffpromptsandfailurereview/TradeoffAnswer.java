package lld.m14.tradeoffpromptsandfailurereview;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The four-part shape of a trade-off answer: the option chosen, the constraint that makes it the
 * right one here, the consequence you accept, and the condition under which you would reverse.
 */
public record TradeoffAnswer(String option, String constraint, String consequence, String reversalCondition) {

    /** Names of parts that are blank, or that merely repeat another part. */
    public List<String> missingParts() {
        List<String> missing = new ArrayList<>();
        if (blank(option)) missing.add("option");
        if (blank(constraint)) missing.add("constraint");
        if (blank(consequence)) missing.add("consequence");
        if (blank(reversalCondition)) {
            missing.add("reversalCondition");
        } else if (normalized(reversalCondition).equals(normalized(constraint))) {
            missing.add("reversalCondition (repeats the constraint instead of naming what would change)");
        }
        return missing;
    }

    public boolean isComplete() {
        return missingParts().isEmpty();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String normalized(String s) {
        return s.strip().toLowerCase(Locale.ROOT);
    }
}
