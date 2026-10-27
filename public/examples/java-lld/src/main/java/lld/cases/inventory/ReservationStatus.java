package lld.cases.inventory;

/** ACTIVE is the only non-terminal status; the other three are terminal. */
public enum ReservationStatus {
    ACTIVE,
    COMMITTED,
    RELEASED,
    EXPIRED;

    public boolean isTerminal() {
        return this != ACTIVE;
    }
}
