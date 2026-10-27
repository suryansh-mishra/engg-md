package lld.m04.invariantsandillegalstates;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import lld.m04.invariantsandillegalstates.Shipment.Cancelled;
import lld.m04.invariantsandillegalstates.Shipment.Created;
import lld.m04.invariantsandillegalstates.Shipment.Delivered;
import lld.m04.invariantsandillegalstates.Shipment.Dispatched;
import lld.m04.invariantsandillegalstates.demo.FlaggedShipment;
import org.junit.jupiter.api.Test;

class ShipmentInvariantTest {

    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    void flagModelAdmitsTwelveIllegalCombinationsOutOfSixteen() {
        int legal = 0;
        int total = 0;
        boolean[] bools = {false, true};
        for (boolean dispatched : bools) {
            for (boolean delivered : bools) {
                for (boolean cancelled : bools) {
                    for (String tracking : new String[] {null, "TRK-1"}) {
                        FlaggedShipment s = new FlaggedShipment();
                        s.dispatched = dispatched;
                        s.delivered = delivered;
                        s.cancelled = cancelled;
                        s.trackingNumber = tracking;
                        total++;
                        if (s.isLegal()) {
                            legal++;
                        }
                    }
                }
            }
        }
        assertEquals(16, total);
        assertEquals(4, legal);
    }

    @Test
    void invariant1_dispatchedRequiresTrackingNumber() {
        Created created = Shipment.create("s-1");
        assertThrows(IllegalArgumentException.class, () -> created.dispatch(" ", T0));
        assertThrows(NullPointerException.class, () -> created.dispatch(null, T0));
    }

    @Test
    void invariant2_deliveryCannotPrecedeDispatch() {
        Dispatched dispatched = Shipment.create("s-1").dispatch("TRK-1", T0);
        assertThrows(IllegalArgumentException.class, () -> dispatched.deliver(T0.minusSeconds(1)));
        assertEquals(T0, dispatched.deliver(T0).deliveredAt());
    }

    @Test
    void invariant3_cancellationNeedsAReason() {
        Created created = Shipment.create("s-1");
        assertThrows(IllegalArgumentException.class, () -> created.cancel(""));
        assertEquals("out of stock", created.cancel("out of stock").reason());
    }

    @Test
    void invariant4_directConstructionCannotSkipRules() {
        assertThrows(IllegalArgumentException.class, () -> new Delivered("s-1", "TRK-1", T0, T0.minusSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> new Dispatched(" ", "TRK-1", T0));
        assertThrows(IllegalArgumentException.class, () -> new Cancelled("s-1", " "));
    }

    @Test
    void invariant5_everyStateIsHandledByAnExhaustiveSwitch() {
        Shipment created = Shipment.create("s-1");
        Shipment dispatched = ((Created) created).dispatch("TRK-1", T0);
        Shipment delivered = ((Dispatched) dispatched).deliver(T0.plusSeconds(60));
        Shipment cancelled = Shipment.create("s-2").cancel("duplicate");

        assertEquals("created", describe(created));
        assertEquals("in transit TRK-1", describe(dispatched));
        assertEquals("delivered after PT1M", describe(delivered));
        assertEquals("cancelled: duplicate", describe(cancelled));
    }

    private static String describe(Shipment shipment) {
        return switch (shipment) {
            case Created c -> "created";
            case Dispatched d -> "in transit " + d.trackingNumber();
            case Delivered d -> "delivered after " + java.time.Duration.between(d.dispatchedAt(), d.deliveredAt());
            case Cancelled c -> "cancelled: " + c.reason();
        };
    }
}
