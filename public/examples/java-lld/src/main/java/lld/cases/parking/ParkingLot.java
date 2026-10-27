package lld.cases.parking;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One parking lot: assigns spots, issues tickets and prices exits.
 *
 * <p>Thread safety: fully thread-safe. One {@link ReentrantLock} guards every mutable field, so each
 * public method is a single atomic step. The injected policies are invoked while the lock is held and
 * must therefore be pure and fast. Wall time comes from the injected {@link Clock}; if it returns an
 * earlier instant at exit than at entry (a clock step backwards) the stay is priced as zero duration.
 *
 * <p>Failure atomicity: every method performs all work that can throw (clock read, policy calls,
 * validation) before the first mutation.
 */
public final class ParkingLot {
    /** No free spot of a suitable size, as chosen by the allocation policy. */
    public static final class LotFullException extends RuntimeException {
        public LotFullException(VehicleSize size) {
            super("no free spot for " + size);
        }
    }

    /** The plate already holds an active ticket. */
    public static final class VehicleAlreadyParkedException extends RuntimeException {
        public VehicleAlreadyParkedException(String plate) {
            super("vehicle already parked: " + plate);
        }
    }

    /** The ticket id was never issued by this lot. */
    public static final class UnknownTicketException extends RuntimeException {
        public UnknownTicketException(TicketId id) {
            super("unknown ticket " + id.value());
        }
    }

    /** The ticket was issued but has already been used to exit. */
    public static final class TicketAlreadyUsedException extends RuntimeException {
        public TicketAlreadyUsedException(TicketId id) {
            super("ticket already used " + id.value());
        }
    }

    private final Clock clock;
    private final AllocationPolicy allocation;
    private final PricingPolicy pricing;
    private final ReentrantLock lock = new ReentrantLock();

    // All fields below are guarded by lock.
    private final EnumMap<VehicleSize, TreeSet<Spot>> freeBySize = new EnumMap<>(VehicleSize.class);
    private final Map<TicketId, Ticket> active = new HashMap<>();
    private final Set<String> parkedPlates = new HashSet<>();
    private long nextTicketId = 1;

    public ParkingLot(Clock clock, AllocationPolicy allocation, PricingPolicy pricing, Collection<Spot> spots) {
        if (clock == null || allocation == null || pricing == null) {
            throw new NullPointerException("clock, allocation and pricing are required");
        }
        if (spots.isEmpty()) {
            throw new IllegalArgumentException("a lot needs at least one spot");
        }
        this.clock = clock;
        this.allocation = allocation;
        this.pricing = pricing;
        for (VehicleSize size : VehicleSize.values()) {
            freeBySize.put(size, new TreeSet<>());
        }
        Set<Spot> seen = new HashSet<>();
        for (Spot spot : spots) {
            boolean samePosition = !seen.add(new Spot(spot.level(), spot.number(), VehicleSize.SMALL));
            if (samePosition) {
                throw new IllegalArgumentException("duplicate spot position: " + spot);
            }
            freeBySize.get(spot.size()).add(spot);
        }
    }

    /**
     * Admits a vehicle and issues a ticket.
     *
     * @throws VehicleAlreadyParkedException if the plate holds an active ticket
     * @throws LotFullException if the policy finds no spot
     */
    public Ticket enter(String plate, VehicleSize size) {
        if (plate == null || plate.isBlank()) {
            throw new IllegalArgumentException("plate must not be blank");
        }
        if (size == null) {
            throw new NullPointerException("size");
        }
        lock.lock();
        try {
            if (parkedPlates.contains(plate)) {
                throw new VehicleAlreadyParkedException(plate);
            }
            Spot spot = allocation.choose(size, this::nearestFree).orElseThrow(() -> new LotFullException(size));
            if (!size.fitsIn(spot.size()) || !freeBySize.get(spot.size()).contains(spot)) {
                throw new IllegalStateException("allocation policy returned an unusable spot: " + spot);
            }
            Ticket ticket = new Ticket(new TicketId(nextTicketId), plate, size, spot, clock.instant());
            freeBySize.get(spot.size()).remove(spot);
            parkedPlates.add(plate);
            active.put(ticket.id(), ticket);
            nextTicketId++;
            return ticket;
        } finally {
            lock.unlock();
        }
    }

    /** The fee if the vehicle left now. Does not change any state. */
    public Money quote(TicketId id) {
        lock.lock();
        try {
            Ticket ticket = requireActive(id);
            return pricing.fee(ticket.vehicleSize(), stay(ticket, clock.instant()));
        } finally {
            lock.unlock();
        }
    }

    /**
     * Closes the ticket, frees the spot and returns the receipt. A ticket exits once.
     *
     * @throws UnknownTicketException if the id was never issued
     * @throws TicketAlreadyUsedException if it was issued and already closed
     */
    public Receipt exit(TicketId id) {
        lock.lock();
        try {
            Ticket ticket = requireActive(id);
            Instant now = clock.instant();
            Duration parked = stay(ticket, now);
            Money fee = pricing.fee(ticket.vehicleSize(), parked);
            active.remove(id);
            parkedPlates.remove(ticket.plate());
            freeBySize.get(ticket.spot().size()).add(ticket.spot());
            return new Receipt(ticket, now, parked, fee);
        } finally {
            lock.unlock();
        }
    }

    /** Number of free spots in which a vehicle of this size could currently be parked. */
    public int freeSpotCount(VehicleSize size) {
        lock.lock();
        try {
            int count = 0;
            for (VehicleSize spotSize : VehicleSize.values()) {
                if (size.fitsIn(spotSize)) {
                    count += freeBySize.get(spotSize).size();
                }
            }
            return count;
        } finally {
            lock.unlock();
        }
    }

    public int activeTicketCount() {
        lock.lock();
        try {
            return active.size();
        } finally {
            lock.unlock();
        }
    }

    private Optional<Spot> nearestFree(VehicleSize spotSize) {
        TreeSet<Spot> free = freeBySize.get(spotSize);
        return free.isEmpty() ? Optional.empty() : Optional.of(free.first());
    }

    private Ticket requireActive(TicketId id) {
        Ticket ticket = active.get(id);
        if (ticket != null) {
            return ticket;
        }
        // Ids are issued 1, 2, 3... so an id below the counter that is not active has exited already.
        if (id.value() < nextTicketId) {
            throw new TicketAlreadyUsedException(id);
        }
        throw new UnknownTicketException(id);
    }

    private static Duration stay(Ticket ticket, Instant now) {
        Duration parked = Duration.between(ticket.entryTime(), now);
        return parked.isNegative() ? Duration.ZERO : parked;
    }
}
