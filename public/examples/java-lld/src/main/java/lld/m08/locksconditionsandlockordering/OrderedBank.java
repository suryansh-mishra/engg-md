package lld.m08.locksconditionsandlockordering;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Accounts moved between by acquiring both locks in ascending id order.
 *
 * <p>Invariant: the sum of balances is constant under {@link #transfer}; no balance goes
 * negative. Each {@link Account} balance is guarded by that account's lock. Because every
 * transfer takes the lower-id lock first, the "waits-for" graph among accounts cannot contain a
 * cycle from transfers alone. Callers must not hold any account lock when they call in.
 *
 * <p>Thread safety: thread-safe for transfers and {@link Account#balance()}.
 */
public final class OrderedBank {
    private OrderedBank() {}

    public static final class Account {
        private final long id;
        private final ReentrantLock lock = new ReentrantLock();
        private long balance;

        public Account(long id, long balance) {
            this.id = id;
            this.balance = balance;
        }

        public long id() {
            return id;
        }

        public long balance() {
            lock.lock();
            try {
                return balance;
            } finally {
                lock.unlock();
            }
        }
    }

    public static boolean transfer(Account from, Account to, long amount) {
        if (from.id == to.id) {
            throw new IllegalArgumentException("cannot transfer to the same account");
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        Account first = from.id < to.id ? from : to;
        Account second = first == from ? to : from;
        first.lock.lock();
        try {
            second.lock.lock();
            try {
                if (from.balance < amount) {
                    return false;
                }
                from.balance -= amount;
                to.balance += amount;
                return true;
            } finally {
                second.lock.unlock();
            }
        } finally {
            first.lock.unlock();
        }
    }
}
