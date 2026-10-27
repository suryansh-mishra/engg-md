package lld.m05.commandvisitorandthepatternbudget;

import java.util.ArrayList;
import java.util.List;

/** Several commands as one: applied in order, undone in reverse, and all-or-nothing if one fails midway. */
public final class CompositeEdit implements EditCommand {
    private final List<EditCommand> steps;

    public CompositeEdit(List<? extends EditCommand> steps) {
        this.steps = List.copyOf(steps);
    }

    @Override
    public void apply(TextBuffer buffer) {
        List<EditCommand> done = new ArrayList<>();
        try {
            for (EditCommand step : steps) {
                step.apply(buffer);
                done.add(step);
            }
        } catch (RuntimeException e) {
            for (int i = done.size() - 1; i >= 0; i--) {
                done.get(i).undo(buffer);
            }
            throw e;
        }
    }

    @Override
    public void undo(TextBuffer buffer) {
        for (int i = steps.size() - 1; i >= 0; i--) {
            steps.get(i).undo(buffer);
        }
    }

    @Override
    public String describe() {
        return "composite of " + steps.size();
    }
}
