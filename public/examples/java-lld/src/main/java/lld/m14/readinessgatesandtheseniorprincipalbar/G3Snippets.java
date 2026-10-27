package lld.m14.readinessgatesandtheseniorprincipalbar;

import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Gate G3's six broken snippets, each with a corrected version. The races are made repeatable by a
 * {@link Gap}: a hook the test uses to hold two threads at the exact point where they interleave.
 * Snippets 3 and 4 are timing- and JIT-dependent in their broken form, so the broken forms are
 * never run; only the fixed worker of snippet 4 is exercised by a test, and snippet 3's fix
 * (final fields, JLS 17.5) is shown for reading because no test can force a stale read.
 */
public final class G3Snippets {

    private G3Snippets() {}

    /** A pause point between the read and the write. Production code uses {@link #NONE}. */
    @FunctionalInterface
    public interface Gap {
        Gap NONE = () -> {};

        void pause();

        /** Both callers wait for each other for at most {@code millis}, then go on whether or not the other arrived. */
        static Gap rendezvous(long millis) {
            CyclicBarrier barrier = new CyclicBarrier(2);
            return () -> {
                try {
                    barrier.await(millis, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (BrokenBarrierException | TimeoutException e) {
                    // the other party never arrived: the code under test serialized them, which is the point
                }
            };
        }
    }

    // ---- 1. check-then-act (race condition) ----

    public static final class BrokenClaim {
        private boolean claimed;
        private final Gap gap;

        public BrokenClaim(Gap gap) {
            this.gap = gap;
        }

        public boolean claim() {
            if (!claimed) {
                gap.pause();
                claimed = true;
                return true;
            }
            return false;
        }
    }

    public static final class FixedClaim {
        private boolean claimed; // guarded by this
        private final Gap gap;

        public FixedClaim(Gap gap) {
            this.gap = gap;
        }

        public synchronized boolean claim() {
            if (!claimed) {
                gap.pause();
                claimed = true;
                return true;
            }
            return false;
        }
    }

    // ---- 2. lost update (race condition on a read-modify-write) ----

    public static final class BrokenCounter {
        private int value;
        private final Gap gap;

        public BrokenCounter(Gap gap) {
            this.gap = gap;
        }

        public void increment() {
            int read = value;
            gap.pause();
            value = read + 1;
        }

        public int value() {
            return value;
        }
    }

    public static final class FixedCounter {
        private int value; // guarded by this
        private final Gap gap;

        public FixedCounter(Gap gap) {
            this.gap = gap;
        }

        public synchronized void increment() {
            int read = value;
            gap.pause();
            value = read + 1;
        }

        public synchronized int value() {
            return value;
        }
    }

    // ---- 3. unsafe publication (data race): fix is final fields ----
    // Broken form (not executed): a non-final field assigned in the constructor and the object
    // published through a plain static field. A reader may see the default value.

    public static final class SafeSettings {
        private final int timeoutMillis;
        private final String region;

        public SafeSettings(int timeoutMillis, String region) {
            this.timeoutMillis = timeoutMillis;
            this.region = region;
        }

        public int timeoutMillis() {
            return timeoutMillis;
        }

        public String region() {
            return region;
        }
    }

    // ---- 4. missing volatile flag (data race): fix is volatile ----
    // Broken form (not executed): "boolean stopped" read in a loop without synchronization; the
    // JMM allows the loop to never observe the write.

    public static final class StoppableWorker implements Runnable {
        private volatile boolean stopRequested;
        private volatile long iterations;

        public void requestStop() {
            stopRequested = true;
        }

        @Override
        public void run() {
            long count = 0;
            while (!stopRequested) {
                count++;
                iterations = count;
            }
        }

        public long iterations() {
            return iterations;
        }
    }

    // ---- 5. lock-order deadlock ----
    // Both versions use tryLock with a timeout so a test can observe the cycle without hanging.

    public static final class Account {
        final int id;
        final ReentrantLock lock = new ReentrantLock();
        private long balance;

        public Account(int id, long balance) {
            this.id = id;
            this.balance = balance;
        }

        public long balance() {
            return balance;
        }
    }

    /** Locks "from" then "to": two opposite transfers form a cycle. */
    public static boolean brokenTransfer(Account from, Account to, long amount, Gap gap, long waitMillis)
            throws InterruptedException {
        from.lock.lockInterruptibly();
        try {
            gap.pause();
            if (!to.lock.tryLock(waitMillis, TimeUnit.MILLISECONDS)) {
                gap.pause(); // keep holding "from" until the other caller has failed too, so the cycle is seen from both sides
                return false; // stands in for "blocks forever" in the real bug
            }
            try {
                from.balance -= amount;
                to.balance += amount;
                return true;
            } finally {
                to.lock.unlock();
            }
        } finally {
            from.lock.unlock();
        }
    }

    /** Always locks the lower id first, so no cycle is possible. */
    public static boolean orderedTransfer(Account from, Account to, long amount, Gap gap, long waitMillis)
            throws InterruptedException {
        Account first = from.id < to.id ? from : to;
        Account second = first == from ? to : from;
        if (!first.lock.tryLock(waitMillis, TimeUnit.MILLISECONDS)) {
            return false;
        }
        try {
            gap.pause();
            if (!second.lock.tryLock(waitMillis, TimeUnit.MILLISECONDS)) {
                return false;
            }
            try {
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

    // ---- 6. compound use of a concurrent map ----

    public static final class BrokenWordCount {
        private final Map<String, Integer> counts = new ConcurrentHashMap<>();
        private final Gap gap;

        public BrokenWordCount(Gap gap) {
            this.gap = gap;
        }

        public void add(String word) {
            Integer current = counts.get(word);
            gap.pause();
            counts.put(word, current == null ? 1 : current + 1);
        }

        public int count(String word) {
            return counts.getOrDefault(word, 0);
        }
    }

    public static final class FixedWordCount {
        private final Map<String, Integer> counts = new ConcurrentHashMap<>();

        public void add(String word) {
            counts.merge(word, 1, Integer::sum); // one atomic operation on the map
        }

        public int count(String word) {
            return counts.getOrDefault(word, 0);
        }
    }

    /** Used by tests of the fixed flag worker to avoid an unbounded wait. */
    public static boolean runUntilStopped(StoppableWorker worker, long waitMillis) throws InterruptedException {
        Thread thread = new Thread(worker, "worker");
        thread.start();
        while (worker.iterations() == 0 && thread.isAlive()) {
            Thread.onSpinWait();
        }
        worker.requestStop();
        thread.join(waitMillis);
        boolean stopped = !thread.isAlive();
        if (!stopped) {
            thread.interrupt();
        }
        return stopped;
    }
}
