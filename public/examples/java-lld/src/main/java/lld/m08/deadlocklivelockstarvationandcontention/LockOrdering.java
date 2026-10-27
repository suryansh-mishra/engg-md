package lld.m08.deadlocklivelockstarvationandcontention;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Three ways to stay out of a lock cycle when two locks are needed.
 *
 * <ul>
 *   <li>{@link #withBothOrdered}: every caller takes the lock with the smaller rank first.
 *   <li>{@link #tryBoth}: timed {@code tryLock} with a bounded number of attempts; gives the
 *       caller {@code false} instead of waiting forever. Releasing the first lock between
 *       attempts is what removes hold-and-wait.
 *   <li>{@link Striped}: keys map to a fixed set of locks; multi-key work takes stripes in index
 *       order.
 * </ul>
 *
 * <p>Thread safety: all methods are thread-safe. None of them calls foreign code while holding a
 * lock except the {@code action} the caller supplies, which must not call back into code that
 * takes other locks out of order.
 */
public final class LockOrdering {
    private LockOrdering() {}

    public static void withBothOrdered(
            long rankA, Lock lockA, long rankB, Lock lockB, Runnable action) {
        if (rankA == rankB) {
            throw new IllegalArgumentException("ranks must differ");
        }
        Lock first = rankA < rankB ? lockA : lockB;
        Lock second = rankA < rankB ? lockB : lockA;
        first.lock();
        try {
            second.lock();
            try {
                action.run();
            } finally {
                second.unlock();
            }
        } finally {
            first.unlock();
        }
    }

    /** Returns true if the action ran. Each attempt holds at most one lock while it waits. */
    public static boolean tryBoth(
            Lock first, Lock second, int maxAttempts, long perLockTimeoutMillis, Runnable action)
            throws InterruptedException {
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (!first.tryLock(perLockTimeoutMillis, TimeUnit.MILLISECONDS)) {
                continue;
            }
            try {
                if (second.tryLock(perLockTimeoutMillis, TimeUnit.MILLISECONDS)) {
                    try {
                        action.run();
                        return true;
                    } finally {
                        second.unlock();
                    }
                }
            } finally {
                first.unlock();
            }
        }
        return false;
    }

    /** Fixed number of locks guarding hash-partitioned counters. */
    public static final class Striped {
        private final ReentrantLock[] locks;
        private final long[] counts;

        public Striped(int stripes) {
            if (stripes <= 0) {
                throw new IllegalArgumentException("stripes must be positive");
            }
            this.locks = new ReentrantLock[stripes];
            this.counts = new long[stripes];
            for (int i = 0; i < stripes; i++) {
                locks[i] = new ReentrantLock();
            }
        }

        private int stripe(String key) {
            return Math.floorMod(key.hashCode(), locks.length);
        }

        public void increment(String key) {
            int s = stripe(key);
            locks[s].lock();
            try {
                counts[s]++;
            } finally {
                locks[s].unlock();
            }
        }

        /** Moves one count between the stripes of two keys, taking stripes in index order. */
        public void moveOne(String from, String to) {
            int a = stripe(from);
            int b = stripe(to);
            if (a == b) {
                return;
            }
            int low = Math.min(a, b);
            int high = Math.max(a, b);
            locks[low].lock();
            try {
                locks[high].lock();
                try {
                    counts[a]--;
                    counts[b]++;
                } finally {
                    locks[high].unlock();
                }
            } finally {
                locks[low].unlock();
            }
        }

        /** Takes every stripe in index order, so the total is a consistent snapshot. */
        public long total() {
            for (ReentrantLock lock : locks) {
                lock.lock();
            }
            try {
                long sum = 0;
                for (long c : counts) {
                    sum += c;
                }
                return sum;
            } finally {
                for (int i = locks.length - 1; i >= 0; i--) {
                    locks[i].unlock();
                }
            }
        }
    }
}
