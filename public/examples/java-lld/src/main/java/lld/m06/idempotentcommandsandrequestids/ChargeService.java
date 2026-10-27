package lld.m06.idempotentcommandsandrequestids;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

/**
 * In-process idempotent charge. Thread safety: the key table is guarded by this instance's monitor, which is
 * never held while the gateway runs; concurrent duplicates observe an IN_PROGRESS claim instead of blocking.
 *
 * <p>Lifecycle of one key: absent -> IN_PROGRESS -> COMPLETED (kept for {@code retention}) -> expired (absent).
 * A gateway failure removes the claim and rethrows: this class cannot know whether the provider acted, so a
 * retry may charge twice unless the provider also honours the key. In-process dedupe also vanishes with the JVM.
 */
public final class ChargeService {

    private enum Phase { IN_PROGRESS, COMPLETED }

    private static final class Entry {
        final ChargeRequest.Fingerprint fingerprint;
        Phase phase = Phase.IN_PROGRESS;
        ChargeReceipt receipt;
        Instant expiresAt;

        Entry(ChargeRequest.Fingerprint fingerprint) {
            this.fingerprint = fingerprint;
        }
    }

    private final Clock clock;
    private final Duration retention;
    private final Gateway gateway;
    private final Map<String, Entry> entries = new HashMap<>();
    private long receiptSequence;

    public ChargeService(Clock clock, Duration retention, Gateway gateway) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        Objects.requireNonNull(retention, "retention");
        if (retention.isNegative() || retention.isZero()) {
            throw new IllegalArgumentException("retention must be positive");
        }
        this.retention = retention;
    }

    public ChargeReceipt charge(ChargeRequest request) {
        Objects.requireNonNull(request, "request");
        Entry mine = claimOrReplay(request);
        if (mine.phase == Phase.COMPLETED) {
            return mine.receipt;
        }
        String providerRef;
        try {
            providerRef = gateway.charge(request.accountId(), request.amountMinor(), request.currency());
        } catch (RuntimeException e) {
            release(request.idempotencyKey(), mine);
            throw e;
        }
        return complete(request, mine, providerRef);
    }

    /** Removes expired entries; returns how many were removed. Called lazily and callable by a scheduled job. */
    public synchronized int purgeExpired() {
        Instant now = clock.instant();
        int removed = 0;
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();) {
            Entry e = it.next();
            if (e.phase == Phase.COMPLETED && !now.isBefore(e.expiresAt)) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    public synchronized int trackedKeys() {
        return entries.size();
    }

    private synchronized Entry claimOrReplay(ChargeRequest request) {
        String key = request.idempotencyKey();
        Entry existing = entries.get(key);
        if (existing != null && existing.phase == Phase.COMPLETED && !clock.instant().isBefore(existing.expiresAt)) {
            entries.remove(key);
            existing = null;
        }
        if (existing == null) {
            Entry fresh = new Entry(request.fingerprint());
            entries.put(key, fresh);
            return fresh;
        }
        if (!existing.fingerprint.equals(request.fingerprint())) {
            throw new IdempotencyConflictException(key);
        }
        if (existing.phase == Phase.IN_PROGRESS) {
            throw new RequestInProgressException(key);
        }
        return existing;
    }

    private synchronized ChargeReceipt complete(ChargeRequest request, Entry entry, String providerRef) {
        Instant now = clock.instant();
        entry.receipt = new ChargeReceipt("rc-" + (++receiptSequence) + "-" + providerRef, request.idempotencyKey(),
                request.accountId(), request.amountMinor(), request.currency(), now);
        entry.expiresAt = now.plus(retention);
        entry.phase = Phase.COMPLETED;
        return entry.receipt;
    }

    private synchronized void release(String key, Entry mine) {
        entries.remove(key, mine);
    }
}
