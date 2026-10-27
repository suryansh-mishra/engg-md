package lld.m08.synchronizedmonitorsandvisibility.demo;

import lld.m08.synchronizedmonitorsandvisibility.Ledger.Snapshot;

/**
 * Broken on purpose: writers and readers synchronize on different monitors, so they exclude
 * nobody but themselves. A reader can observe the ledger between the two writes, and there is no
 * unlock-then-lock edge between the writer and the reader either.
 *
 * <p>Thread safety: NOT thread-safe, despite the keyword on every method body.
 */
public final class WrongLockLedger {
    private final Object writeLock = new Object();
    private final Object readLock = new Object();
    private final Runnable insideCriticalSection;
    private int left;
    private int right;

    public WrongLockLedger(int left, int right, Runnable insideCriticalSection) {
        this.left = left;
        this.right = right;
        this.insideCriticalSection = insideCriticalSection;
    }

    public void move(int amount) {
        synchronized (writeLock) {
            left -= amount;
            insideCriticalSection.run();
            right += amount;
        }
    }

    public Snapshot snapshot() {
        synchronized (readLock) {
            return new Snapshot(left, right);
        }
    }
}
