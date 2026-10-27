package lld.cases.elevator;

/** What a car is doing. {@code DOORS_OPEN} implies the car is stopped at its floor. */
public enum CarMode {
    IDLE,
    MOVING,
    DOORS_OPEN
}
