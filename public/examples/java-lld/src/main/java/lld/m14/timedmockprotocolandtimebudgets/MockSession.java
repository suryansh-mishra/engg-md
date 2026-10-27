package lld.m14.timedmockprotocolandtimebudgets;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * A timed mock driven by an injected monotonic tick source (nanoseconds), so tests can move time
 * by hand. The learner (or a partner) calls {@link #declare(Phase)} when they move on; the
 * session compares that with the phase the clock says it should be in and advises what to cut.
 * Not thread-safe: one person holds the stopwatch.
 */
public final class MockSession {

    private final MockFormat format;
    private final LongSupplier nanoClock;
    private final long startNanos;
    private Phase declared = Phase.CLARIFY;
    private final List<String> transcript = new ArrayList<>();

    public MockSession(MockFormat format, LongSupplier nanoClock) {
        this.format = Objects.requireNonNull(format, "format");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        this.startNanos = nanoClock.getAsLong();
    }

    public long elapsedMinutes() {
        return TimeUnit.NANOSECONDS.toMinutes(nanoClock.getAsLong() - startNanos);
    }

    public boolean isOver() {
        return elapsedMinutes() >= format.totalMinutes();
    }

    public Optional<Phase> clockPhase() {
        return format.phaseAt(elapsedMinutes());
    }

    public Phase declaredPhase() {
        return declared;
    }

    /** Moves the declared phase forward; going back is not allowed because the clock cannot go back. */
    public void declare(Phase next) {
        if (next.ordinal() < declared.ordinal()) {
            throw new IllegalArgumentException("cannot return from " + declared + " to " + next);
        }
        transcript.add(elapsedMinutes() + "' " + declared + " -> " + next);
        declared = next;
    }

    /** Phases behind the clock; zero or negative means on time or ahead. */
    public int phasesBehind() {
        int clock = clockPhase().map(Phase::ordinal).orElse(Phase.values().length - 1);
        return clock - declared.ordinal();
    }

    /** What to cut now: the declared phase's cut when behind, nothing when on time. */
    public Optional<String> advice() {
        if (phasesBehind() <= 0) {
            return Optional.empty();
        }
        return Optional.of(declared.cutIfLate());
    }

    public List<String> transcript() {
        return List.copyOf(transcript);
    }
}
