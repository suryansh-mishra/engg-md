package lld.m14.whiteboarddiagramsandnarration;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A diagram-only run: which step was drawn at which minute, and the one-sentence claim spoken
 * while drawing it. {@link #problems()} is the checklist a reviewer applies to a recording.
 */
public final class DiagramRun {

    public static final int BUDGET_MINUTES = 10;
    /** Labels that belong in code, not on a whiteboard: getters, setters, and field-type noise. */
    private static final Pattern CODE_NOISE = Pattern.compile("\\b(get|set|is)[A-Z]\\w*\\(|\\bprivate\\b|\\bpublic\\b");

    public record Mark(DiagramStep step, double minute, String spokenClaim, List<String> labels) {
        public Mark {
            labels = List.copyOf(labels);
        }
    }

    private final List<Mark> marks = new ArrayList<>();

    public DiagramRun draw(DiagramStep step, double minute, String spokenClaim, String... labels) {
        marks.add(new Mark(step, minute, spokenClaim, List.of(labels)));
        return this;
    }

    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        Set<DiagramStep> seen = EnumSet.noneOf(DiagramStep.class);
        Mark previous = null;
        for (Mark mark : marks) {
            seen.add(mark.step());
            if (previous != null && mark.step().ordinal() < previous.step().ordinal()) {
                problems.add(mark.step() + " drawn after " + previous.step() + ": out of order");
            }
            if (previous != null && mark.minute() < previous.minute()) {
                problems.add("minute marks go backwards at " + mark.step());
            }
            if (mark.spokenClaim() == null || mark.spokenClaim().isBlank()) {
                problems.add(mark.step() + " drawn without a spoken claim");
            }
            for (String label : mark.labels()) {
                if (CODE_NOISE.matcher(label).find()) {
                    problems.add("label belongs in code, not on the board: '" + label + "'");
                }
            }
            previous = mark;
        }
        for (DiagramStep step : DiagramStep.values()) {
            if (!seen.contains(step)) {
                problems.add("missing step " + step);
            }
        }
        if (previous != null && previous.minute() > BUDGET_MINUTES) {
            problems.add("finished at minute " + previous.minute() + ", budget is " + BUDGET_MINUTES);
        }
        return problems;
    }

    public boolean isClean() {
        return problems().isEmpty();
    }
}
