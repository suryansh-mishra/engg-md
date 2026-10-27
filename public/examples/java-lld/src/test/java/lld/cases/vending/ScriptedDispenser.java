package lld.cases.vending;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

/** Scripted hardware fake: each call consumes the next planned result; an empty script means success. */
final class ScriptedDispenser implements Dispenser {
    enum Result {
        DELIVERED,
        FAILED,
        UNCERTAIN,
        CRASH
    }

    private final Queue<Result> script = new ArrayDeque<>();
    private final List<String> calls = new ArrayList<>();

    ScriptedDispenser plan(Result... results) {
        script.addAll(List.of(results));
        return this;
    }

    List<String> calls() {
        return calls;
    }

    @Override
    public void dispense(String slot) throws DispenseFailedException, DispenseUncertainException {
        calls.add(slot);
        Result result = script.isEmpty() ? Result.DELIVERED : script.remove();
        switch (result) {
            case DELIVERED -> {
            }
            case FAILED -> throw new DispenseFailedException("motor jam on " + slot);
            case UNCERTAIN -> throw new DispenseUncertainException("drop sensor timeout on " + slot);
            case CRASH -> throw new IllegalStateException("driver bug on " + slot);
        }
    }
}
