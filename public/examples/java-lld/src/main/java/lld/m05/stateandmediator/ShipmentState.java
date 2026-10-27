package lld.m05.stateandmediator;

/**
 * State pattern: one object per lifecycle state. Each operation returns the next state, so a state object
 * never touches the context and a refused operation cannot leave the context half changed. The default
 * implementation of every operation refuses; a state overrides only what it allows.
 */
public sealed interface ShipmentState
        permits ShipmentState.Created, ShipmentState.Packed, ShipmentState.Shipped,
                ShipmentState.Delivered, ShipmentState.Cancelled {

    String name();

    default ShipmentState pack() {
        throw refuse("pack");
    }

    default ShipmentState ship(String trackingNumber) {
        throw refuse("ship");
    }

    default ShipmentState deliver() {
        throw refuse("deliver");
    }

    default ShipmentState cancel() {
        throw refuse("cancel");
    }

    private IllegalTransitionException refuse(String operation) {
        return new IllegalTransitionException(operation + " is not allowed in state " + name());
    }

    record Created() implements ShipmentState {
        public String name() {
            return "CREATED";
        }

        public ShipmentState pack() {
            return new Packed();
        }

        public ShipmentState cancel() {
            return new Cancelled();
        }
    }

    record Packed() implements ShipmentState {
        public String name() {
            return "PACKED";
        }

        public ShipmentState ship(String trackingNumber) {
            if (trackingNumber == null || trackingNumber.isBlank()) {
                throw new IllegalArgumentException("tracking number is required to ship");
            }
            return new Shipped(trackingNumber);
        }

        public ShipmentState cancel() {
            return new Cancelled();
        }
    }

    /** Carries data that only exists in this state. */
    record Shipped(String trackingNumber) implements ShipmentState {
        public String name() {
            return "SHIPPED";
        }

        public ShipmentState deliver() {
            return new Delivered();
        }
    }

    record Delivered() implements ShipmentState {
        public String name() {
            return "DELIVERED";
        }
    }

    record Cancelled() implements ShipmentState {
        public String name() {
            return "CANCELLED";
        }
    }

    final class IllegalTransitionException extends IllegalStateException {
        IllegalTransitionException(String message) {
            super(message);
        }
    }
}
