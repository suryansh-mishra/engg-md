package lld.m04.invariantsandillegalstates.demo;

/**
 * Deliberately weak model: four independent flags and a nullable tracking number. The
 * compiler accepts all 2^3 flag combinations times "tracking present or absent".
 */
public final class FlaggedShipment {

    public boolean dispatched;
    public boolean delivered;
    public boolean cancelled;
    public String trackingNumber;

    /** The rules a reader would write on a whiteboard, applied after the fact. */
    public boolean isLegal() {
        if (cancelled && (dispatched || delivered)) {
            return false;
        }
        if (delivered && !dispatched) {
            return false;
        }
        boolean needsTracking = dispatched;
        return needsTracking == (trackingNumber != null && !trackingNumber.isBlank());
    }
}
