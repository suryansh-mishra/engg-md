package lld.m05.stateandmediator;

/**
 * The context. It owns the current state and replaces it only after the state has accepted the operation,
 * so an illegal call or invalid argument leaves the state unchanged. Thread safe: every operation holds the
 * monitor of this object, so of two concurrent ship calls exactly one succeeds.
 */
public final class Shipment {
    private ShipmentState state = new ShipmentState.Created();

    public synchronized void pack() {
        state = state.pack();
    }

    public synchronized void ship(String trackingNumber) {
        state = state.ship(trackingNumber);
    }

    public synchronized void deliver() {
        state = state.deliver();
    }

    public synchronized void cancel() {
        state = state.cancel();
    }

    public synchronized ShipmentState state() {
        return state;
    }

    /** Present only while shipped; the tracking number does not exist in any other state. */
    public synchronized String trackingNumber() {
        return state instanceof ShipmentState.Shipped shipped ? shipped.trackingNumber() : null;
    }

    @Override
    public synchronized String toString() {
        return "Shipment[" + state.name() + "]";
    }
}
