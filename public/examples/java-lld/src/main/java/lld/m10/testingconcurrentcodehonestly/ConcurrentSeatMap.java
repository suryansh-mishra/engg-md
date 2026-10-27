package lld.m10.testingconcurrentcodehonestly;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * The fixed seat map: the check and the act are one atomic {@code putIfAbsent} on a
 * {@link ConcurrentHashMap}.
 *
 * <p>Invariant: a seat's owner is written at most once. Guard: the map's per-key atomicity;
 * a {@code true} return happens-before later reads of that key by the map's memory-consistency
 * guarantees. No lock is held across a call into caller code.
 *
 * <p>Thread safety: thread-safe.
 */
public final class ConcurrentSeatMap implements SeatMap {
    private final ConcurrentMap<Integer, String> owners = new ConcurrentHashMap<>();

    @Override
    public boolean book(int seat, String customer) {
        return owners.putIfAbsent(seat, customer) == null;
    }

    @Override
    public String ownerOf(int seat) {
        return owners.get(seat);
    }
}
