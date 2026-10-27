package lld.m11.inprocessatomicityversusdatabasetransactions;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A SIMULATION of the contract of a single-node transactional store, not a database. It models three promises
 * only: a transaction's writes are invisible until commit; commit publishes all of them at once (readers see none
 * or all); and committed state survives the loss of any client ("the process crashed") because it lives in this
 * object, which stands in for durable storage. It does not model disks, isolation levels, locks or deadlocks.
 * Thread-safe: commit and snapshot synchronize on the instance.
 */
public final class SimulatedDatabase {

    private final Map<String, Long> committed = new HashMap<>();
    private final Hook hook;

    public SimulatedDatabase(Map<String, Long> opening, Hook hook) {
        this.committed.putAll(opening);
        this.hook = Objects.requireNonNull(hook, "hook");
    }

    public Tx begin() {
        return new Tx();
    }

    public synchronized Map<String, Long> snapshot() {
        return Map.copyOf(committed);
    }

    private synchronized void applyAtomically(Map<String, Long> writes) {
        Map<String, Long> next = new HashMap<>(committed);
        int written = 0;
        for (Map.Entry<String, Long> e : writes.entrySet()) {
            next.put(e.getKey(), e.getValue());
            if (++written == 1) {
                hook.at("mid-commit");
            }
        }
        committed.clear();
        committed.putAll(next);
    }

    /** One client-side transaction. Not thread-safe; abandon it by simply dropping the reference ("crash"). */
    public final class Tx {
        private final Map<String, Long> staged = new HashMap<>();
        private boolean finished;

        public long read(String key) {
            Long own = staged.get(key);
            if (own != null) {
                return own;
            }
            synchronized (SimulatedDatabase.this) {
                return committed.getOrDefault(key, 0L);
            }
        }

        public void write(String key, long value) {
            requireOpen();
            staged.put(key, value);
        }

        public void commit() {
            requireOpen();
            finished = true;
            applyAtomically(staged);
        }

        public void rollback() {
            requireOpen();
            finished = true;
            staged.clear();
        }

        private void requireOpen() {
            if (finished) {
                throw new IllegalStateException("transaction already finished");
            }
        }
    }
}
