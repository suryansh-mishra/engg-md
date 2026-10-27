package lld.cases.parking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import lld.cases.parking.ParkingLot.LotFullException;
import lld.cases.parking.ParkingLot.TicketAlreadyUsedException;
import lld.cases.parking.ParkingLot.UnknownTicketException;
import lld.cases.parking.ParkingLot.VehicleAlreadyParkedException;
import lld.cases.parking.TieredPricing.Rate;
import org.junit.jupiter.api.Test;

class ParkingLotTest {
    private static final Rate RATE = new Rate(new Money(500), new Money(300), new Money(2000));

    private final TestClock clock = new TestClock(java.time.Instant.parse("2026-10-25T08:00:00Z"));

    private static PricingPolicy flatPricing() {
        Map<VehicleSize, Rate> rates = new EnumMap<>(VehicleSize.class);
        for (VehicleSize size : VehicleSize.values()) {
            rates.put(size, RATE);
        }
        return new TieredPricing(Duration.ofMinutes(15), rates);
    }

    private ParkingLot lot(AllocationPolicy policy, Spot... spots) {
        return new ParkingLot(clock, policy, flatPricing(), List.of(spots));
    }

    @Test
    void nearestPolicyTakesTheClosestSpotEvenWhenItIsLarger() {
        ParkingLot lot = lot(new NearestSpotPolicy(),
                new Spot(0, 0, VehicleSize.LARGE), new Spot(0, 1, VehicleSize.SMALL), new Spot(1, 0, VehicleSize.SMALL));
        assertEquals(new Spot(0, 0, VehicleSize.LARGE), lot.enter("A", VehicleSize.SMALL).spot());
    }

    @Test
    void bestFitPolicyKeepsLargeSpotsForLargeVehicles() {
        ParkingLot lot = lot(new BestFitPolicy(),
                new Spot(0, 0, VehicleSize.LARGE), new Spot(0, 1, VehicleSize.SMALL), new Spot(1, 0, VehicleSize.SMALL));
        assertEquals(new Spot(0, 1, VehicleSize.SMALL), lot.enter("A", VehicleSize.SMALL).spot());
        assertEquals(new Spot(1, 0, VehicleSize.SMALL), lot.enter("B", VehicleSize.SMALL).spot());
        assertEquals(new Spot(0, 0, VehicleSize.LARGE), lot.enter("C", VehicleSize.SMALL).spot());
    }

    @Test
    void largeVehicleNeverUsesSmallerSpots() {
        ParkingLot lot = lot(new BestFitPolicy(), new Spot(0, 0, VehicleSize.SMALL), new Spot(0, 1, VehicleSize.MEDIUM));
        assertThrows(LotFullException.class, () -> lot.enter("TRUCK", VehicleSize.LARGE));
        assertEquals(2, lot.freeSpotCount(VehicleSize.SMALL));
        assertEquals(0, lot.freeSpotCount(VehicleSize.LARGE));
    }

    @Test
    void exitFreesTheSpotAndTicketIdsAreNeverReused() {
        ParkingLot lot = lot(new NearestSpotPolicy(), new Spot(0, 0, VehicleSize.SMALL));
        Ticket first = lot.enter("A", VehicleSize.SMALL);
        lot.exit(first.id());
        Ticket second = lot.enter("B", VehicleSize.SMALL);
        assertEquals(first.spot(), second.spot());
        assertTrue(second.id().value() > first.id().value());
    }

    @Test
    void aTicketExitsOnceAndUnknownIdsAreDistinguished() {
        ParkingLot lot = lot(new NearestSpotPolicy(), new Spot(0, 0, VehicleSize.SMALL));
        Ticket ticket = lot.enter("A", VehicleSize.SMALL);
        lot.exit(ticket.id());
        assertThrows(TicketAlreadyUsedException.class, () -> lot.exit(ticket.id()));
        assertThrows(UnknownTicketException.class, () -> lot.exit(new TicketId(99)));
        assertEquals(1, lot.freeSpotCount(VehicleSize.SMALL));
    }

    @Test
    void aPlateCannotHoldTwoActiveTicketsButCanReturnAfterExit() {
        ParkingLot lot = lot(new NearestSpotPolicy(), new Spot(0, 0, VehicleSize.SMALL), new Spot(0, 1, VehicleSize.SMALL));
        Ticket ticket = lot.enter("A", VehicleSize.SMALL);
        assertThrows(VehicleAlreadyParkedException.class, () -> lot.enter("A", VehicleSize.SMALL));
        lot.exit(ticket.id());
        lot.enter("A", VehicleSize.SMALL);
        assertEquals(1, lot.activeTicketCount());
    }

    @Test
    void feeComesFromTheInjectedClockAndQuoteDoesNotChangeState() {
        ParkingLot lot = lot(new NearestSpotPolicy(), new Spot(0, 0, VehicleSize.MEDIUM));
        Ticket ticket = lot.enter("A", VehicleSize.MEDIUM);
        clock.advance(Duration.ofMinutes(150));
        assertEquals(new Money(1100), lot.quote(ticket.id()));
        assertEquals(1, lot.activeTicketCount());
        Receipt receipt = lot.exit(ticket.id());
        assertEquals(Duration.ofMinutes(150), receipt.parked());
        assertEquals(new Money(1100), receipt.fee());
        assertEquals(clock.instant(), receipt.exitTime());
    }

    @Test
    void aClockStepBackwardsIsPricedAsZeroDuration() {
        ParkingLot lot = lot(new NearestSpotPolicy(), new Spot(0, 0, VehicleSize.SMALL));
        Ticket ticket = lot.enter("A", VehicleSize.SMALL);
        clock.advance(Duration.ofHours(-3));
        Receipt receipt = lot.exit(ticket.id());
        assertEquals(Duration.ZERO, receipt.parked());
        assertEquals(Money.ZERO, receipt.fee());
    }

    @Test
    void aMisbehavingAllocationPolicyLeavesNoPartialState() {
        Spot real = new Spot(0, 0, VehicleSize.SMALL);
        AllocationPolicy broken = (vehicle, free) -> java.util.Optional.of(new Spot(9, 9, VehicleSize.LARGE));
        ParkingLot lot = lot(broken, real);
        assertThrows(IllegalStateException.class, () -> lot.enter("A", VehicleSize.SMALL));
        assertEquals(0, lot.activeTicketCount());
        assertEquals(1, lot.freeSpotCount(VehicleSize.SMALL));
    }

    @Test
    void aPricingFailureOnExitKeepsTheTicketActive() {
        PricingPolicy failing = (vehicle, parked) -> {
            throw new ArithmeticException("pricing overflow");
        };
        ParkingLot lot = new ParkingLot(clock, new NearestSpotPolicy(), failing, List.of(new Spot(0, 0, VehicleSize.SMALL)));
        Ticket ticket = lot.enter("A", VehicleSize.SMALL);
        assertThrows(ArithmeticException.class, () -> lot.exit(ticket.id()));
        assertEquals(1, lot.activeTicketCount());
        assertEquals(0, lot.freeSpotCount(VehicleSize.SMALL));
        assertThrows(ArithmeticException.class, () -> lot.exit(ticket.id()));
    }

    @Test
    void duplicateSpotPositionsAreRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> lot(new NearestSpotPolicy(),
                new Spot(0, 0, VehicleSize.SMALL), new Spot(0, 0, VehicleSize.LARGE)));
    }
}
