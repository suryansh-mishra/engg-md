package lld.m05.stateandmediator.demo;

/**
 * Anti-example: lifecycle as three booleans. Four states are meant (created, packed, shipped, cancelled) but
 * the flags can express eight, and {@code cancel} forgets to check {@code shipped}.
 */
public final class FlagShipment {
    private boolean packed;
    private boolean shipped;
    private boolean cancelled;

    public void pack() {
        if (cancelled) {
            throw new IllegalStateException("cancelled");
        }
        packed = true;
    }

    public void ship() {
        if (!packed || cancelled) {
            throw new IllegalStateException("cannot ship");
        }
        shipped = true;
    }

    public void cancel() {
        cancelled = true;
    }

    public boolean impossible() {
        return shipped && cancelled;
    }
}
