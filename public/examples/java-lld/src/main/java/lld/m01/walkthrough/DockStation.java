package lld.m01.walkthrough;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Worked example for the eight-stage walkthrough: a bike-dock station with a fixed number of docks.
 *
 * <p>Invariants: (1) {@code dockedCount() <= capacity()}; (2) a bike id is docked at most once;
 * (3) {@link #checkOut()} releases the bike that has been docked the longest.
 *
 * <p><strong>Thread-safety:</strong> fully synchronized on {@code this}. The queue and the
 * set are guarded by that one monitor, so each public method is atomic with respect to the
 * others and its effects are visible to the next caller of any method.
 */
public final class DockStation {

    public record BikeId(String value) {
        public BikeId {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("bike id must not be blank");
            }
        }
    }

    /** Outcome of {@link #dock}. A sealed type: callers must handle every case. */
    public sealed interface DockResult permits Docked, StationFull, AlreadyDocked {}

    public record Docked(int dockedCountAfter) implements DockResult {}

    public record StationFull() implements DockResult {}

    public record AlreadyDocked() implements DockResult {}

    private final int capacity;
    private final ArrayDeque<BikeId> docked = new ArrayDeque<>();
    private final Set<BikeId> dockedIds = new HashSet<>();

    public DockStation(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        this.capacity = capacity;
    }

    public int capacity() {
        return capacity;
    }

    public synchronized int dockedCount() {
        return docked.size();
    }

    public synchronized DockResult dock(BikeId bike) {
        if (bike == null) {
            throw new NullPointerException("bike");
        }
        if (dockedIds.contains(bike)) {
            return new AlreadyDocked();
        }
        if (docked.size() == capacity) {
            return new StationFull();
        }
        docked.addLast(bike);
        dockedIds.add(bike);
        return new Docked(docked.size());
    }

    /** Releases the longest-docked bike, or returns empty if the station has none. */
    public synchronized Optional<BikeId> checkOut() {
        BikeId oldest = docked.pollFirst();
        if (oldest != null) {
            dockedIds.remove(oldest);
        }
        return Optional.ofNullable(oldest);
    }
}
