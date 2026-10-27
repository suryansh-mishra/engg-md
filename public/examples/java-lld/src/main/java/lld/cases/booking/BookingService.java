package lld.cases.booking;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Per-resource calendar of half-open intervals with a hold-then-confirm lifecycle.
 *
 * <p>Invariant: for each resource, the live entries (HELD and not past deadline, or CONFIRMED) never overlap. Each
 * resource keeps its live entries in a {@link TreeMap} keyed by start; because they never overlap, an overlap query
 * only needs the entry at or before the new start and the entries that start inside the new interval.
 *
 * <p>Thread safety: fully thread-safe. One {@link ReentrantLock} per resource guards that resource's map and the
 * status of its entries; different resources never contend. Deadlines use the injected wall {@link Clock}, so a clock
 * stepped backwards extends holds and one stepped forwards shortens them: that is a stated limitation, not a bug.
 */
public final class BookingService {
    private static final class Entry {
        final BookingId id;
        final Resource resource;
        final Interval interval;
        final String owner;
        final Instant holdDeadline;
        BookingStatus status = BookingStatus.HELD;

        Entry(BookingId id, Resource resource, Interval interval, String owner, Instant holdDeadline) {
            this.id = id;
            this.resource = resource;
            this.interval = interval;
            this.owner = owner;
            this.holdDeadline = holdDeadline;
        }

        boolean pastDeadline(Instant now) {
            return status == BookingStatus.HELD && !now.isBefore(holdDeadline);
        }
    }

    private static final class Resource {
        final String id;
        final ReentrantLock lock = new ReentrantLock();
        final TreeMap<Instant, Entry> liveByStart = new TreeMap<>();

        Resource(String id) {
            this.id = id;
        }
    }

    private final Clock clock;
    private final ConcurrentMap<String, Resource> resources = new ConcurrentHashMap<>();
    private final ConcurrentMap<BookingId, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();

    public BookingService(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Blocks the interval for {@code ttl}. Competing holds and bookings see the interval as taken until it expires. */
    public Hold hold(String resourceId, Interval interval, String owner, Duration ttl) {
        requireText(resourceId, "resourceId");
        requireText(owner, "owner");
        Objects.requireNonNull(interval, "interval");
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive: " + ttl);
        }
        Resource resource = resources.computeIfAbsent(resourceId, Resource::new);
        resource.lock.lock();
        try {
            Instant now = clock.instant();
            Interval conflict = firstLiveConflict(resource, interval, now);
            if (conflict != null) {
                throw new SlotUnavailableException(resourceId, interval, conflict);
            }
            Entry entry = new Entry(new BookingId(ids.incrementAndGet()), resource, interval, owner, now.plus(ttl));
            resource.liveByStart.put(interval.start(), entry);
            entries.put(entry.id, entry);
            return new Hold(entry.id, resourceId, interval, owner, entry.holdDeadline);
        } finally {
            resource.lock.unlock();
        }
    }

    /** Converts a live hold into a confirmed booking. Fails at or after the deadline and frees the slot. */
    public Booking confirm(BookingId id) {
        Entry entry = find(id);
        Resource resource = entry.resource;
        resource.lock.lock();
        try {
            if (entry.status == BookingStatus.EXPIRED) {
                throw new HoldExpiredException(id);
            }
            if (entry.status != BookingStatus.HELD) {
                throw new BookingStateException(id, entry.status, "confirm");
            }
            if (entry.pastDeadline(clock.instant())) {
                retire(entry, BookingStatus.EXPIRED);
                throw new HoldExpiredException(id);
            }
            entry.status = BookingStatus.CONFIRMED;
            return new Booking(id, resource.id, entry.interval, entry.owner);
        } finally {
            resource.lock.unlock();
        }
    }

    /** Gives up a hold. Returns false if it was already released or expired; confirmed bookings need {@link #cancel}. */
    public boolean releaseHold(BookingId id) {
        Entry entry = find(id);
        entry.resource.lock.lock();
        try {
            switch (entry.status) {
                case HELD -> {
                    retire(entry, entry.pastDeadline(clock.instant()) ? BookingStatus.EXPIRED : BookingStatus.RELEASED);
                    return true;
                }
                case RELEASED, EXPIRED -> {
                    return false;
                }
                default -> throw new BookingStateException(id, entry.status, "release");
            }
        } finally {
            entry.resource.lock.unlock();
        }
    }

    /** Cancels a confirmed booking. Returns false if it was already cancelled. */
    public boolean cancel(BookingId id) {
        Entry entry = find(id);
        entry.resource.lock.lock();
        try {
            switch (entry.status) {
                case CONFIRMED -> {
                    retire(entry, BookingStatus.CANCELLED);
                    return true;
                }
                case CANCELLED -> {
                    return false;
                }
                default -> throw new BookingStateException(id, entry.status, "cancel");
            }
        } finally {
            entry.resource.lock.unlock();
        }
    }

    /** Whether the interval is free right now. A hint only: another caller may take it before the next call. */
    public boolean isFree(String resourceId, Interval interval) {
        Resource resource = resources.get(resourceId);
        if (resource == null) {
            return true;
        }
        resource.lock.lock();
        try {
            return firstLiveConflict(resource, interval, clock.instant()) == null;
        } finally {
            resource.lock.unlock();
        }
    }

    /** Live intervals of one resource in start order. Expired holds are purged first. */
    public List<Interval> blocked(String resourceId) {
        Resource resource = resources.get(resourceId);
        if (resource == null) {
            return List.of();
        }
        resource.lock.lock();
        try {
            purgeExpired(resource, clock.instant());
            List<Interval> result = new ArrayList<>(resource.liveByStart.size());
            for (Entry entry : resource.liveByStart.values()) {
                result.add(entry.interval);
            }
            return result;
        } finally {
            resource.lock.unlock();
        }
    }

    public Optional<BookingStatus> status(BookingId id) {
        Entry entry = entries.get(id);
        if (entry == null) {
            return Optional.empty();
        }
        entry.resource.lock.lock();
        try {
            return Optional.of(entry.pastDeadline(clock.instant()) ? BookingStatus.EXPIRED : entry.status);
        } finally {
            entry.resource.lock.unlock();
        }
    }

    /** Expires every hold whose deadline has been reached, across all resources. Returns how many. */
    public int expireDue() {
        Instant now = clock.instant();
        int total = 0;
        for (Resource resource : resources.values()) {
            resource.lock.lock();
            try {
                total += purgeExpired(resource, now);
            } finally {
                resource.lock.unlock();
            }
        }
        return total;
    }

    /** Drops terminal entries from the id registry. Returns the number removed. */
    public int forgetTerminal() {
        int removed = 0;
        for (Map.Entry<BookingId, Entry> mapped : entries.entrySet()) {
            Entry entry = mapped.getValue();
            entry.resource.lock.lock();
            try {
                if (!entry.status.blocks() && entries.remove(mapped.getKey(), entry)) {
                    removed++;
                }
            } finally {
                entry.resource.lock.unlock();
            }
        }
        return removed;
    }

    private Interval firstLiveConflict(Resource resource, Interval wanted, Instant now) {
        for (Entry candidate : overlapping(resource, wanted)) {
            if (candidate.pastDeadline(now)) {
                retire(candidate, BookingStatus.EXPIRED);
            }
        }
        List<Entry> live = overlapping(resource, wanted);
        return live.isEmpty() ? null : live.get(0).interval;
    }

    /** Entries overlapping the interval: the one starting at or before its start, then those starting inside it. */
    private static List<Entry> overlapping(Resource resource, Interval wanted) {
        List<Entry> found = new ArrayList<>(2);
        Map.Entry<Instant, Entry> floor = resource.liveByStart.floorEntry(wanted.start());
        if (floor != null && floor.getValue().interval.overlaps(wanted)) {
            found.add(floor.getValue());
        }
        NavigableMap<Instant, Entry> inside = resource.liveByStart.subMap(wanted.start(), false, wanted.end(), false);
        found.addAll(inside.values());
        return found;
    }

    private static int purgeExpired(Resource resource, Instant now) {
        List<Entry> stale = new ArrayList<>();
        for (Entry entry : resource.liveByStart.values()) {
            if (entry.pastDeadline(now)) {
                stale.add(entry);
            }
        }
        for (Entry entry : stale) {
            retire(entry, BookingStatus.EXPIRED);
        }
        return stale.size();
    }

    /** Must be called with the resource lock held. */
    private static void retire(Entry entry, BookingStatus terminal) {
        entry.resource.liveByStart.remove(entry.interval.start(), entry);
        entry.status = terminal;
    }

    private Entry find(BookingId id) {
        Objects.requireNonNull(id, "id");
        Entry entry = entries.get(id);
        if (entry == null) {
            throw new UnknownBookingException(id);
        }
        return entry;
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must be non-blank");
        }
    }
}
