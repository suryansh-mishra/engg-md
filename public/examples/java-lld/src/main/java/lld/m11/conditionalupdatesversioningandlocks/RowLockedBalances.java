package lld.m11.conditionalupdatesversioningandlocks;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Pessimistic analogue of {@code SELECT ... FOR UPDATE}: a per-key lock held across read-modify-write. Locks are
 * always taken in sorted key order, which removes lock-order deadlocks between concurrent multi-key updates.
 * Lock acquisition uses a timeout so a bug becomes an exception instead of a hang. In-process only: a real
 * row lock lives in the database and is released when its transaction ends, even on crash.
 */
public final class RowLockedBalances {

    private final Map<String, Long> balances = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final long lockTimeoutMillis;

    public RowLockedBalances(Map<String, Long> opening, long lockTimeoutMillis) {
        balances.putAll(opening);
        opening.keySet().forEach(k -> locks.put(k, new ReentrantLock()));
        this.lockTimeoutMillis = lockTimeoutMillis;
    }

    public long balance(String key) {
        return balances.get(Objects.requireNonNull(key, "key"));
    }

    /** Moves money between two rows, locking both in sorted order. */
    public void transfer(String from, String to, long amount) throws InterruptedException {
        if (from.equals(to)) {
            throw new IllegalArgumentException("from and to must differ");
        }
        Map<String, ReentrantLock> ordered = new TreeMap<>();
        ordered.put(from, locks.get(from));
        ordered.put(to, locks.get(to));
        List<ReentrantLock> taken = new ArrayList<>();
        try {
            for (ReentrantLock lock : ordered.values()) {
                if (!lock.tryLock(lockTimeoutMillis, TimeUnit.MILLISECONDS)) {
                    throw new IllegalStateException("lock wait timeout");
                }
                taken.add(lock);
            }
            long available = balances.get(from);
            if (available < amount) {
                throw new IllegalStateException("insufficient funds in " + from);
            }
            balances.put(from, available - amount);
            balances.put(to, balances.get(to) + amount);
        } finally {
            for (int i = taken.size() - 1; i >= 0; i--) {
                taken.get(i).unlock();
            }
        }
    }

    public long total() {
        return balances.values().stream().mapToLong(Long::longValue).sum();
    }
}
