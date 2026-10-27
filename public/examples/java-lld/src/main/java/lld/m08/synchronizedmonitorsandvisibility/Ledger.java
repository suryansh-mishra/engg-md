package lld.m08.synchronizedmonitorsandvisibility;

/**
 * Two balances whose sum is conserved by every transfer.
 *
 * <p>Invariant: {@code left + right == total}. Both fields are guarded by the monitor of
 * {@code this}; every read and every write, including {@link #snapshot()}, takes that same lock.
 * The unlock at the end of {@link #move(int)} happens-before the next lock of this monitor
 * (JLS 17.4.5), so a snapshot taken afterwards sees both halves of the update.
 *
 * <p>Thread safety: thread-safe. The hook runs while the lock is held and the invariant is
 * temporarily broken; it exists so tests can pause the writer mid-update.
 */
public final class Ledger {
    /** An immutable view of both balances taken under the lock. */
    public record Snapshot(int left, int right) {
        public int sum() {
            return left + right;
        }
    }

    private final Runnable insideCriticalSection;
    private int left;
    private int right;

    public Ledger(int left, int right, Runnable insideCriticalSection) {
        this.left = left;
        this.right = right;
        this.insideCriticalSection = insideCriticalSection;
    }

    public synchronized void move(int amount) {
        left -= amount;
        insideCriticalSection.run();
        right += amount;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(left, right);
    }
}
