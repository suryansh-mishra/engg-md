package lld.m11.inprocessatomicityversusdatabasetransactions;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Balances in the memory of ONE JVM, guarded by ONE lock. What the lock gives: mutual exclusion among threads
 * that use this lock, so compound updates do not interleave. What it does not give: rollback when an update
 * throws half-way, survival of a process crash, or any effect on another lock domain or system.
 */
public final class LockedAccounts {

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, Long> balances;
    private final Hook hook;

    public LockedAccounts(Map<String, Long> opening, Hook hook) {
        this.balances = new HashMap<>(opening);
        this.hook = Objects.requireNonNull(hook, "hook");
    }

    public void deposit(String account, long amount) {
        lock.lock();
        try {
            balances.merge(account, amount, Math::addExact);
        } finally {
            lock.unlock();
        }
    }

    /** Debit then credit under the lock. A failure at the hook leaves the debit applied. */
    public void transfer(String from, String to, long amount) {
        lock.lock();
        try {
            balances.merge(from, -amount, Math::addExact);
            hook.at("after-debit");
            balances.merge(to, amount, Math::addExact);
        } finally {
            lock.unlock();
        }
    }

    public long balance(String account) {
        lock.lock();
        try {
            return balances.getOrDefault(account, 0L);
        } finally {
            lock.unlock();
        }
    }

    public long total() {
        lock.lock();
        try {
            return balances.values().stream().mapToLong(Long::longValue).sum();
        } finally {
            lock.unlock();
        }
    }
}
