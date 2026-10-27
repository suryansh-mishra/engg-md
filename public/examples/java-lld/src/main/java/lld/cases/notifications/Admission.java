package lld.cases.notifications;

/** What {@code submit} decided. Only ACCEPTED queues work; every other value is visible to the caller. */
public enum Admission {
    ACCEPTED,
    /** The id was already admitted (in progress or finished and still tracked); nothing was sent again. */
    DUPLICATE,
    /** Recorded, but preferences left no channel to send on. */
    SUPPRESSED,
    UNKNOWN_RECIPIENT,
    /** A channel lane had no free capacity; nothing was queued on any channel and nothing was recorded. */
    REJECTED_BUSY,
    /** The bounded dedupe table is full of notifications still in progress. */
    REJECTED_TRACKING_FULL
}
