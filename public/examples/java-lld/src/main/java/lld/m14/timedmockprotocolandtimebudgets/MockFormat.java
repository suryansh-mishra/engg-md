package lld.m14.timedmockprotocolandtimebudgets;

import java.util.Optional;

/** The two mock formats. Each array holds the minute at which the phase with the same index ends. */
public enum MockFormat {
    MINUTES_45(new int[] {5, 12, 17, 35, 41, 45}),
    MINUTES_60(new int[] {6, 15, 22, 44, 54, 60});

    private final int[] phaseEnds;

    MockFormat(int[] phaseEnds) {
        this.phaseEnds = phaseEnds;
    }

    public int totalMinutes() {
        return phaseEnds[phaseEnds.length - 1];
    }

    public int phaseEnd(Phase phase) {
        return phaseEnds[phase.ordinal()];
    }

    public int phaseStart(Phase phase) {
        return phase.ordinal() == 0 ? 0 : phaseEnds[phase.ordinal() - 1];
    }

    public int phaseLength(Phase phase) {
        return phaseEnd(phase) - phaseStart(phase);
    }

    /** The phase containing a minute mark in [0, total); empty once time is up. */
    public Optional<Phase> phaseAt(long minute) {
        if (minute < 0) {
            throw new IllegalArgumentException("negative minute: " + minute);
        }
        for (Phase phase : Phase.values()) {
            if (minute < phaseEnd(phase)) {
                return Optional.of(phase);
            }
        }
        return Optional.empty();
    }
}
