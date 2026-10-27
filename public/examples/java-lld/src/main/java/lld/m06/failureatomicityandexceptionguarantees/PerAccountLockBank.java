package lld.m06.failureatomicityandexceptionguarantees;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Each account has its own lock and each of the two steps is individually synchronized. Every field access is
 * data-race-free, yet the transfer as a whole is not atomic: another thread can observe the debit without the
 * credit. Individually synchronized updates are not a transaction. Kept to demonstrate the observation.
 */
public final class PerAccountLockBank implements Bank {

    private final Map<String, Long> balances;
    private final Map<String, ReentrantLock> locks = new HashMap<>();
    private final Fault fault;

    public PerAccountLockBank(Map<String, Long> opening, Fault fault) {
        this.balances = new ConcurrentHashMap<>(opening);
        opening.keySet().forEach(k -> locks.put(k, new ReentrantLock()));
        this.fault = Objects.requireNonNull(fault, "fault");
    }

    @Override
    public void transfer(String from, String to, long amount) {
        debit(from, amount);
        fault.at("between-debit-and-credit");
        credit(to, amount);
    }

    private void debit(String account, long amount) {
        ReentrantLock lock = locks.get(account);
        lock.lock();
        try {
            balances.put(account, balances.get(account) - amount);
        } finally {
            lock.unlock();
        }
    }

    private void credit(String account, long amount) {
        ReentrantLock lock = locks.get(account);
        lock.lock();
        try {
            balances.put(account, balances.get(account) + amount);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long balance(String account) {
        ReentrantLock lock = locks.get(account);
        lock.lock();
        try {
            return balances.get(account);
        } finally {
            lock.unlock();
        }
    }

    /** Reads each account under its own lock, one at a time: a consistent view of each, not of the whole. */
    @Override
    public long total() {
        long sum = 0;
        for (String account : locks.keySet()) {
            sum += balance(account);
        }
        return sum;
    }

    @Override
    public Map<String, Long> snapshot() {
        Map<String, Long> copy = new HashMap<>();
        for (String account : locks.keySet()) {
            copy.put(account, balance(account));
        }
        return copy;
    }
}
