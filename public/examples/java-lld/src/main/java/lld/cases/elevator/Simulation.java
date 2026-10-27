package lld.cases.elevator;

import java.util.ArrayList;
import java.util.List;

/** Runs a controller on the calling thread for a bounded number of ticks. */
public final class Simulation {
    private Simulation() {
    }

    /** {@code quiet} is false if {@code maxTicks} ran out while work remained. */
    public record Result(boolean quiet, long ticksRun, List<TickReport.Served> served) {
    }

    /** Ticks until nothing is queued, moving or open, or until {@code maxTicks} ticks have run. */
    public static Result runUntilQuiet(ElevatorController controller, long maxTicks) {
        if (maxTicks < 0) {
            throw new IllegalArgumentException("maxTicks must not be negative");
        }
        List<TickReport.Served> served = new ArrayList<>();
        long ran = 0;
        while (ran < maxTicks && controller.busy()) {
            served.addAll(controller.tick().served());
            ran++;
        }
        return new Result(!controller.busy(), ran, served);
    }
}
