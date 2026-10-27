package lld.m04.commandsresultsanddomainevents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import lld.m04.commandsresultsanddomainevents.CommandResult.Accepted;
import lld.m04.commandsresultsanddomainevents.CommandResult.Reason;
import lld.m04.commandsresultsanddomainevents.CommandResult.Rejected;
import org.junit.jupiter.api.Test;

class ReservationTest {

    private static final Instant T0 = Instant.parse("2026-03-01T09:00:00Z");
    private static final Duration HOLD = Duration.ofMinutes(15);

    private static Reservation held() {
        return Reservation.hold("r-1", 2, T0, HOLD);
    }

    @Test
    void acceptedCommandRecordsOneEventInOrder() {
        Reservation reservation = held();

        CommandResult result = reservation.confirm(T0.plusSeconds(60));

        assertEquals(new Accepted(Reservation.Status.CONFIRMED), result);
        List<ReservationEvent> events = reservation.pullEvents();
        assertEquals(2, events.size());
        assertInstanceOf(ReservationEvent.Held.class, events.get(0));
        assertEquals(new ReservationEvent.Confirmed("r-1", T0.plusSeconds(60)), events.get(1));
    }

    @Test
    void pullingEventsDrainsThem() {
        Reservation reservation = held();
        assertEquals(1, reservation.pullEvents().size());
        assertTrue(reservation.pullEvents().isEmpty());
    }

    @Test
    void rejectedCommandChangesNothingAndRecordsNothing() {
        Reservation reservation = held();
        reservation.pullEvents();

        CommandResult late = reservation.confirm(T0.plus(HOLD));

        assertEquals(new Rejected(Reason.HOLD_EXPIRED), late);
        assertEquals(Reservation.Status.HELD, reservation.status());
        assertTrue(reservation.pullEvents().isEmpty());
    }

    @Test
    void finishedReservationRejectsEveryFurtherCommand() {
        Reservation reservation = held();
        reservation.cancel(T0.plusSeconds(1), "changed plans");

        assertEquals(new Rejected(Reason.ALREADY_FINISHED), reservation.confirm(T0.plusSeconds(2)));
        assertEquals(new Rejected(Reason.ALREADY_FINISHED), reservation.cancel(T0.plusSeconds(2), "again"));
        assertEquals(new Rejected(Reason.NOT_HELD), reservation.expireIfDue(T0.plus(HOLD)));
    }

    @Test
    void sweeperExpiresOnlyDueHolds() {
        Reservation reservation = held();
        assertEquals(new Rejected(Reason.NOT_YET_DUE), reservation.expireIfDue(T0.plusSeconds(1)));
        assertEquals(new Accepted(Reservation.Status.EXPIRED), reservation.expireIfDue(T0.plus(HOLD)));
    }

    @Test
    void serviceUsesTheInjectedClockAndPublishesAfterTheStateChange() {
        List<ReservationEvent> published = new ArrayList<>();
        Clock clock = Clock.fixed(T0.plusSeconds(30), ZoneOffset.UTC);
        ReservationService service = new ReservationService(clock, published::add);
        Reservation reservation = held();

        service.confirm(reservation);

        assertEquals(Reservation.Status.CONFIRMED, reservation.status());
        assertEquals(2, published.size());
        assertEquals(new ReservationEvent.Confirmed("r-1", T0.plusSeconds(30)), published.get(1));
    }

    @Test
    void failedPublishKeepsStateAndReturnsUndeliveredEvents() {
        ReservationService service = new ReservationService(Clock.fixed(T0.plusSeconds(5), ZoneOffset.UTC), event -> {
            if (event instanceof ReservationEvent.Confirmed) {
                throw new IllegalStateException("broker down");
            }
        });
        Reservation reservation = held();

        var failure = assertThrows(ReservationService.PublishFailedException.class, () -> service.confirm(reservation));

        assertEquals(Reservation.Status.CONFIRMED, reservation.status());
        assertEquals(1, failure.undelivered().size());
        assertInstanceOf(ReservationEvent.Confirmed.class, failure.undelivered().get(0));
    }

    @Test
    void invalidHoldArgumentsAreProgrammingErrors() {
        assertThrows(IllegalArgumentException.class, () -> Reservation.hold("r", 0, T0, HOLD));
        assertThrows(IllegalArgumentException.class, () -> Reservation.hold("r", 1, T0, Duration.ZERO));
        assertThrows(NullPointerException.class, () -> held().confirm(null));
    }
}
