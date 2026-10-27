package lld.m08.locksconditionsandlockordering;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * A read-mostly map behind a {@link ReentrantReadWriteLock}, showing the permitted downgrade.
 *
 * <p>Guarded by {@code rw}: {@code data}. Readers share the read lock; writers hold the write
 * lock alone. A thread holding the read lock can NOT acquire the write lock (the API documents
 * that upgrading is not possible, and a blocking attempt would wait forever on itself), but a
 * writer may acquire the read lock before releasing the write lock (downgrading).
 *
 * <p>Thread safety: thread-safe.
 */
public final class ReadMostlyStore {
    private final ReentrantReadWriteLock rw = new ReentrantReadWriteLock();
    private final Map<String, String> data = new HashMap<>();

    public Optional<String> get(String key) {
        rw.readLock().lock();
        try {
            return Optional.ofNullable(data.get(key));
        } finally {
            rw.readLock().unlock();
        }
    }

    public void put(String key, String value) {
        rw.writeLock().lock();
        try {
            data.put(key, value);
        } finally {
            rw.writeLock().unlock();
        }
    }

    /** Writes, then reads back under a downgraded read lock so no other writer intervenes. */
    public String putAndReadBack(String key, String value) {
        rw.writeLock().lock();
        try {
            data.put(key, value);
            rw.readLock().lock();
        } finally {
            rw.writeLock().unlock();
        }
        try {
            return data.get(key);
        } finally {
            rw.readLock().unlock();
        }
    }

    /** Exposes the lock so a test can show that upgrade fails without blocking. */
    ReentrantReadWriteLock lockForTest() {
        return rw;
    }
}
