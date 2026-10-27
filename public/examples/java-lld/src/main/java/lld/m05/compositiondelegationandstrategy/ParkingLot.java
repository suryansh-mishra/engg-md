package lld.m05.compositiondelegationandstrategy;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.ToIntFunction;

/**
 * Owns spots and tickets and delegates two decisions: which spot to give (an
 * {@link AllocationStrategy}, a named policy object) and what to charge (a plain
 * {@code ToIntFunction<Duration>}, because a fee rule is one stateless expression).
 *
 * <p>Thread safety: every public method is synchronized on the lot; strategies run inside it.
 */
public final class ParkingLot {
    private final List<Spot> spots;
    private final AllocationStrategy strategy;
    private final Clock clock;
    private final ToIntFunction<Duration> feeCents;
    private final Map<Integer, Ticket> occupied = new HashMap<>();
    private long nextTicket = 1;

    public ParkingLot(List<Spot> spots, AllocationStrategy strategy, Clock clock, ToIntFunction<Duration> feeCents) {
        this.spots = List.copyOf(spots);
        this.strategy = Objects.requireNonNull(strategy, "strategy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.feeCents = Objects.requireNonNull(feeCents, "feeCents");
    }

    public synchronized Optional<Ticket> park(Vehicle vehicle) {
        List<Spot> candidates = new ArrayList<>();
        for (Spot spot : spots) {
            if (!occupied.containsKey(spot.id()) && spot.fits(vehicle)) {
                candidates.add(spot);
            }
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        Spot chosen = strategy.choose(List.copyOf(candidates), vehicle)
                .orElseThrow(() -> new IllegalStateException("strategy returned nothing for non-empty candidates"));
        if (!candidates.contains(chosen)) {
            throw new IllegalStateException("strategy chose a spot that was not offered: " + chosen);
        }
        Ticket ticket = new Ticket(nextTicket++, chosen.id(), vehicle.plate(), clock.instant());
        occupied.put(chosen.id(), ticket);
        return Optional.of(ticket);
    }

    /** @return the fee in cents; the spot is free again afterwards. */
    public synchronized int leave(Ticket ticket) {
        if (!ticket.equals(occupied.get(ticket.spotId()))) {
            throw new IllegalStateException("ticket not active: " + ticket.number());
        }
        occupied.remove(ticket.spotId());
        return feeCents.applyAsInt(Duration.between(ticket.parkedAt(), clock.instant()));
    }

    public synchronized int freeSpots() {
        return spots.size() - occupied.size();
    }
}
