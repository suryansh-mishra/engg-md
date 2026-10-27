package lld.cases.elevator;

/** Result of {@link ElevatorController#submit}: accepted means queued and now owed service. */
public sealed interface SubmitResult {
    /** Ids are unique and increasing but not dense: a rejected request still consumes one. */
    record Accepted(long id) implements SubmitResult {
    }

    record Rejected(Reason reason) implements SubmitResult {
    }

    enum Reason {
        QUEUE_FULL,
        INVALID_FLOOR,
        INVALID_DIRECTION,
        UNKNOWN_CAR
    }
}
