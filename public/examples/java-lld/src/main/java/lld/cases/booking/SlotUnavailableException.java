package lld.cases.booking;

/** The requested interval overlaps a live hold or a confirmed booking. Nothing was changed. */
public final class SlotUnavailableException extends BookingException {
    private final Interval conflict;

    public SlotUnavailableException(String resourceId, Interval requested, Interval conflict) {
        super("resource " + resourceId + " is not free for " + requested + "; conflicts with " + conflict);
        this.conflict = conflict;
    }

    public Interval conflict() {
        return conflict;
    }
}
