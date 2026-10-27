package lld.m08.deadlocklivelockstarvationandcontention.demo;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Broken on purpose: two tasks take the same two locks in opposite orders, and a hook between the
 * first and second acquisition lets a test make both hold their first lock before either asks for
 * the second. That is a real lock cycle.
 *
 * <p>The second acquisition uses {@code lockInterruptibly} so the test can break the deadlock by
 * interrupting one participant; with a plain {@code lock()} the threads could never be stopped. Every
 * lock the task holds is released in {@code finally}.
 *
 * <p>Thread safety: deadlock-prone by design.
 */
public final class CyclicLocking {
    private final ReentrantLock a = new ReentrantLock();
    private final ReentrantLock b = new ReentrantLock();
    private final Runnable holdingFirst;

    public CyclicLocking(Runnable holdingFirst) {
        this.holdingFirst = holdingFirst;
    }

    public void aThenB() throws InterruptedException {
        takeBoth(a, b);
    }

    public void bThenA() throws InterruptedException {
        takeBoth(b, a);
    }

    private void takeBoth(ReentrantLock first, ReentrantLock second) throws InterruptedException {
        first.lock();
        try {
            holdingFirst.run();
            second.lockInterruptibly();
            second.unlock();
        } finally {
            first.unlock();
        }
    }

    public boolean anyLockHeld() {
        return a.isLocked() || b.isLocked();
    }
}
