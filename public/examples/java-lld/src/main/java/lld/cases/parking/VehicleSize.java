package lld.cases.parking;

/** Closed set of vehicle and spot sizes, ordered from smallest to largest. Immutable. */
public enum VehicleSize {
    SMALL,
    MEDIUM,
    LARGE;

    /** A vehicle fits any spot whose size is at least its own. */
    public boolean fitsIn(VehicleSize spotSize) {
        return spotSize.ordinal() >= ordinal();
    }
}
