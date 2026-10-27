package lld.m04.commandsresultsanddomainevents;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Application service: runs a command, then publishes the events the state change produced.
 *
 * <p>Events leave the aggregate only after the state has changed. If publishing fails, the
 * state change is NOT undone; the exception carries the undelivered events so the caller can
 * retry delivery. A durable system would store the events with the state (see the outbox idea
 * in the persistence module). Not thread-safe.
 */
public final class ReservationService {

    public static final class PublishFailedException extends RuntimeException {
        private final List<ReservationEvent> undelivered;

        PublishFailedException(List<ReservationEvent> undelivered, Throwable cause) {
            super("failed to publish " + undelivered.size() + " event(s); state change was kept", cause);
            this.undelivered = List.copyOf(undelivered);
        }

        public List<ReservationEvent> undelivered() {
            return undelivered;
        }
    }

    private final Clock clock;
    private final Consumer<ReservationEvent> publisher;

    public ReservationService(Clock clock, Consumer<ReservationEvent> publisher) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
    }

    public CommandResult confirm(Reservation reservation) {
        CommandResult result = reservation.confirm(clock.instant());
        publishPending(reservation);
        return result;
    }

    public CommandResult cancel(Reservation reservation, String reason) {
        CommandResult result = reservation.cancel(clock.instant(), reason);
        publishPending(reservation);
        return result;
    }

    public void publishPending(Reservation reservation) {
        List<ReservationEvent> events = reservation.pullEvents();
        for (int i = 0; i < events.size(); i++) {
            try {
                publisher.accept(events.get(i));
            } catch (RuntimeException failure) {
                throw new PublishFailedException(new ArrayList<>(events.subList(i, events.size())), failure);
            }
        }
    }
}
