package lld.cases.elevator;

import java.util.List;

/** What one tick did: the requests whose stop was completed (doors opened at their floor). */
public record TickReport(long tick, List<Served> served) {
    public TickReport {
        served = List.copyOf(served);
    }

    /** Request {@code requestId} was served by {@code car} at {@code floor} during tick {@code tick}. */
    public record Served(long requestId, int car, int floor, long tick) {
    }
}
