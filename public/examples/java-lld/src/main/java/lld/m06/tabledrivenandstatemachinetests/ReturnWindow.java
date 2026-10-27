package lld.m06.tabledrivenandstatemachinetests;

/** Equivalence classes and boundaries for a return window: 0..30 days after delivery are returnable. */
public final class ReturnWindow {

    public static final int DAYS = 30;

    private ReturnWindow() {
    }

    /** @throws IllegalArgumentException when {@code daysSinceDelivery} is negative (delivery in the future) */
    public static boolean allowed(int daysSinceDelivery) {
        if (daysSinceDelivery < 0) {
            throw new IllegalArgumentException("daysSinceDelivery must be >= 0 but was " + daysSinceDelivery);
        }
        return daysSinceDelivery <= DAYS;
    }
}
