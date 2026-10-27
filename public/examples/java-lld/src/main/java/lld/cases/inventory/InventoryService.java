package lld.cases.inventory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * In-process stock ledger with all-or-nothing multi-SKU reservations.
 *
 * <p>Invariants, per SKU: {@code 0 <= reserved <= onHand} and {@code reserved} equals the sum of quantities of ACTIVE
 * reservations that include the SKU.
 *
 * <p>Thread safety: fully thread-safe. Each SKU has one {@link ReentrantLock}. Every operation that touches more than
 * one SKU acquires the locks in ascending SKU order, so two multi-SKU requests cannot wait on each other in a cycle.
 * A reservation's status is written only while holding the locks of all its SKUs. State lives in this JVM; a crash
 * loses it, which is the boundary to a database.
 */
public final class InventoryService {
    private static final class SkuStock {
        final String sku;
        final ReentrantLock lock = new ReentrantLock();
        int onHand;
        int reserved;

        SkuStock(String sku) {
            this.sku = sku;
        }
    }

    private static final class Hold {
        final ReservationId id;
        final List<ReservationLine> lines;
        final Instant expiresAt;
        volatile ReservationStatus status = ReservationStatus.ACTIVE;

        Hold(ReservationId id, List<ReservationLine> lines, Instant expiresAt) {
            this.id = id;
            this.lines = lines;
            this.expiresAt = expiresAt;
        }

        Reservation snapshot() {
            return new Reservation(id, lines, expiresAt, status);
        }
    }

    private final Clock clock;
    private final InventoryObserver observer;
    private final ConcurrentMap<String, SkuStock> stock = new ConcurrentHashMap<>();
    private final ConcurrentMap<ReservationId, Hold> reservations = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();

    public InventoryService(Clock clock) {
        this(clock, InventoryObserver.NONE);
    }

    public InventoryService(Clock clock, InventoryObserver observer) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.observer = Objects.requireNonNull(observer, "observer");
    }

    /**
     * Changes on-hand stock. A positive delta may create the SKU. The change is rejected if it would drop on-hand
     * below the quantity currently reserved.
     */
    public void adjust(String sku, int delta) {
        if (sku == null || sku.isBlank()) {
            throw new IllegalArgumentException("sku must be non-blank");
        }
        SkuStock s = delta >= 0 ? stock.computeIfAbsent(sku, SkuStock::new) : stock.get(sku);
        if (s == null) {
            throw new UnknownSkuException(sku);
        }
        s.lock.lock();
        try {
            int updated = Math.addExact(s.onHand, delta);
            if (updated < s.reserved) {
                throw new InsufficientStockException(sku, -delta, s.onHand - s.reserved);
            }
            s.onHand = updated;
        } finally {
            s.lock.unlock();
        }
    }

    public StockLevel stockLevel(String sku) {
        SkuStock s = stock.get(sku);
        if (s == null) {
            throw new UnknownSkuException(sku);
        }
        s.lock.lock();
        try {
            return new StockLevel(s.onHand, s.reserved);
        } finally {
            s.lock.unlock();
        }
    }

    /**
     * Reserves every line or none. Duplicate SKUs in one request are rejected, not merged, because a silent merge hides
     * a caller bug. If stock is short, expired holds are released once and the check is repeated before failing.
     */
    public Reservation reserve(List<ReservationLine> request, Duration ttl) {
        List<ReservationLine> lines = normalize(request);
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive: " + ttl);
        }
        List<SkuStock> stocks = resolve(lines);
        try {
            return tryReserve(lines, stocks, ttl);
        } catch (InsufficientStockException shortage) {
            if (expireDue() == 0) {
                throw shortage;
            }
            return tryReserve(lines, stocks, ttl);
        }
    }

    /** Turns reserved stock into a permanent decrement of on-hand. Fails if the deadline has been reached. */
    public Reservation commit(ReservationId id) {
        Hold hold = find(id);
        List<SkuStock> stocks = resolve(hold.lines);
        lockAll(stocks);
        try {
            if (hold.status == ReservationStatus.EXPIRED) {
                throw new ReservationExpiredException(id);
            }
            if (hold.status != ReservationStatus.ACTIVE) {
                throw new ReservationStateException(id, hold.status, "commit");
            }
            if (isExpired(hold, clock.instant())) {
                releaseLines(hold, ReservationStatus.EXPIRED);
                throw new ReservationExpiredException(id);
            }
            for (ReservationLine line : hold.lines) {
                SkuStock s = stock.get(line.sku());
                s.onHand -= line.quantity();
                s.reserved -= line.quantity();
            }
            hold.status = ReservationStatus.COMMITTED;
            return hold.snapshot();
        } finally {
            unlockAll(stocks);
        }
    }

    /**
     * Gives reserved stock back. Returns true if this call released it, false if it was already released or expired.
     * Releasing a committed reservation is an error.
     */
    public boolean release(ReservationId id) {
        Hold hold = find(id);
        List<SkuStock> stocks = resolve(hold.lines);
        lockAll(stocks);
        try {
            switch (hold.status) {
                case ACTIVE -> {
                    boolean late = isExpired(hold, clock.instant());
                    releaseLines(hold, late ? ReservationStatus.EXPIRED : ReservationStatus.RELEASED);
                    return true;
                }
                case RELEASED, EXPIRED -> {
                    return false;
                }
                default -> throw new ReservationStateException(id, hold.status, "release");
            }
        } finally {
            unlockAll(stocks);
        }
    }

    /** Sweeps every ACTIVE reservation whose deadline has been reached. Returns how many were expired. */
    public int expireDue() {
        Instant now = clock.instant();
        int expired = 0;
        for (Hold hold : reservations.values()) {
            if (hold.status != ReservationStatus.ACTIVE || !isExpired(hold, now)) {
                continue;
            }
            List<SkuStock> stocks = resolve(hold.lines);
            lockAll(stocks);
            try {
                if (hold.status == ReservationStatus.ACTIVE) {
                    releaseLines(hold, ReservationStatus.EXPIRED);
                    expired++;
                }
            } finally {
                unlockAll(stocks);
            }
        }
        return expired;
    }

    public Optional<Reservation> reservation(ReservationId id) {
        Hold hold = reservations.get(id);
        if (hold == null) {
            return Optional.empty();
        }
        List<SkuStock> stocks = resolve(hold.lines);
        lockAll(stocks);
        try {
            return Optional.of(hold.snapshot());
        } finally {
            unlockAll(stocks);
        }
    }

    /** Drops terminal reservations from memory so the registry does not grow forever. Returns the number removed. */
    public int forgetTerminal() {
        int removed = 0;
        for (Hold hold : reservations.values()) {
            if (hold.status.isTerminal() && reservations.remove(hold.id, hold)) {
                removed++;
            }
        }
        return removed;
    }

    /** Verifies the per-SKU invariants while holding every SKU lock. Intended as a test oracle. */
    public void assertInvariants() {
        List<SkuStock> all = new ArrayList<>(stock.values());
        all.sort(Comparator.comparing(s -> s.sku));
        lockAll(all);
        try {
            Map<String, Integer> activeBySku = new HashMap<>();
            for (Hold hold : reservations.values()) {
                if (hold.status == ReservationStatus.ACTIVE) {
                    for (ReservationLine line : hold.lines) {
                        activeBySku.merge(line.sku(), line.quantity(), Integer::sum);
                    }
                }
            }
            for (SkuStock s : all) {
                if (s.reserved < 0 || s.reserved > s.onHand) {
                    throw new IllegalStateException("broken bounds for " + s.sku + ": " + s.reserved + "/" + s.onHand);
                }
                int active = activeBySku.getOrDefault(s.sku, 0);
                if (active != s.reserved) {
                    throw new IllegalStateException(
                            "reserved " + s.reserved + " != active reservations " + active + " for " + s.sku);
                }
            }
        } finally {
            unlockAll(all);
        }
    }

    private Reservation tryReserve(List<ReservationLine> lines, List<SkuStock> stocks, Duration ttl) {
        Instant expiresAt = clock.instant().plus(ttl);
        lockAll(stocks);
        try {
            for (int i = 0; i < lines.size(); i++) {
                SkuStock s = stocks.get(i);
                int available = s.onHand - s.reserved;
                if (available < lines.get(i).quantity()) {
                    throw new InsufficientStockException(s.sku, lines.get(i).quantity(), available);
                }
            }
            for (int i = 0; i < lines.size(); i++) {
                stocks.get(i).reserved += lines.get(i).quantity();
            }
            Hold hold = new Hold(new ReservationId(ids.incrementAndGet()), lines, expiresAt);
            reservations.put(hold.id, hold);
            return hold.snapshot();
        } finally {
            unlockAll(stocks);
        }
    }

    private void releaseLines(Hold hold, ReservationStatus terminal) {
        for (ReservationLine line : hold.lines) {
            stock.get(line.sku()).reserved -= line.quantity();
        }
        hold.status = terminal;
    }

    private static boolean isExpired(Hold hold, Instant now) {
        return !now.isBefore(hold.expiresAt);
    }

    private Hold find(ReservationId id) {
        Objects.requireNonNull(id, "id");
        Hold hold = reservations.get(id);
        if (hold == null) {
            throw new UnknownReservationException(id);
        }
        return hold;
    }

    private static List<ReservationLine> normalize(List<ReservationLine> request) {
        if (request == null || request.isEmpty()) {
            throw new IllegalArgumentException("reservation needs at least one line");
        }
        Set<String> seen = new HashSet<>();
        TreeMap<String, ReservationLine> sorted = new TreeMap<>();
        for (ReservationLine line : request) {
            Objects.requireNonNull(line, "line");
            if (!seen.add(line.sku())) {
                throw new IllegalArgumentException("duplicate sku in request: " + line.sku());
            }
            sorted.put(line.sku(), line);
        }
        return List.copyOf(sorted.values());
    }

    private List<SkuStock> resolve(List<ReservationLine> lines) {
        List<SkuStock> result = new ArrayList<>(lines.size());
        for (ReservationLine line : lines) {
            SkuStock s = stock.get(line.sku());
            if (s == null) {
                throw new UnknownSkuException(line.sku());
            }
            result.add(s);
        }
        return result;
    }

    /** Locks in the given order, which callers guarantee is ascending by SKU. */
    private void lockAll(List<SkuStock> ordered) {
        int held = 0;
        try {
            for (SkuStock s : ordered) {
                observer.beforeLock(s.sku);
                s.lock.lock();
                held++;
                observer.afterLock(s.sku);
            }
        } catch (RuntimeException | Error failure) {
            for (int i = held - 1; i >= 0; i--) {
                ordered.get(i).lock.unlock();
            }
            throw failure;
        }
    }

    private static void unlockAll(List<SkuStock> ordered) {
        for (int i = ordered.size() - 1; i >= 0; i--) {
            ordered.get(i).lock.unlock();
        }
    }
}
