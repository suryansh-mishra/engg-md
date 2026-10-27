package lld.cases.library;

/** Outcome of {@link Library#placeHold}. */
public sealed interface HoldResult {
    /** Joined the FIFO queue; position 1 is next in line. */
    record Queued(int position) implements HoldResult {
    }

    record Rejected(Rejection reason) implements HoldResult {
    }

    enum Rejection {
        UNKNOWN_TITLE,
        UNKNOWN_MEMBER,
        COPY_AVAILABLE,
        ALREADY_BORROWED,
        ALREADY_QUEUED
    }
}
