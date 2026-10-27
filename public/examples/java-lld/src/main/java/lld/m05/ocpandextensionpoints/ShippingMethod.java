package lld.m05.ocpandextensionpoints;

/**
 * The opposite choice, made on purpose: a closed set. Adding a method is a source change, and the
 * compiler lists every switch that must be updated, because the interface is sealed.
 */
public sealed interface ShippingMethod {
    record Standard() implements ShippingMethod {
    }

    record Express() implements ShippingMethod {
    }

    record Pickup() implements ShippingMethod {
    }

    /** Cents; the switch has no default, so a new permitted type stops this from compiling. */
    static int feeCents(ShippingMethod method) {
        return switch (method) {
            case Standard s -> 499;
            case Express e -> 1299;
            case Pickup p -> 0;
        };
    }
}
