package lld.cases.scheduler.demo;

import java.util.PriorityQueue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Deliberately flawed teaching example: one timer thread that waits for the head job's deadline, but whose
 * {@code schedule} signals only when the queue was empty. A job that is earlier than the one being waited for is ignored
 * until the old deadline passes. Single worker, no cancellation, no shutdown, no bound. Do not copy.
 */
public final class LostWakeupTimer {
    private record Item(long due, Runnable task) { }

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition wake = lock.newCondition();
    private final PriorityQueue<Item> queue = new PriorityQueue<>((a, b) -> Long.compare(a.due() - b.due(), 0));
    private final LongSupplier nanos;
    private final LongConsumer onWait;

    /** {@code onWait} receives the delay about to be waited, or -1 when the timer waits with nothing queued. */
    public LostWakeupTimer(LongSupplier nanos, LongConsumer onWait) {
        this.nanos = nanos;
        this.onWait = onWait;
        Thread thread = new Thread(this::loop, "lost-wakeup-timer");
        thread.setDaemon(true);
        thread.start();
    }

    public void schedule(Runnable task, long delayNanos) {
        lock.lock();
        try {
            boolean wasEmpty = queue.isEmpty();
            queue.add(new Item(nanos.getAsLong() + delayNanos, task));
            if (wasEmpty) {
                wake.signalAll();
            }
            // BUG: no signal when the new job is due before the one the timer is already waiting for
        } finally {
            lock.unlock();
        }
    }

    /** Stands in for the wakeup that a timeout or a spurious wakeup would eventually provide. */
    public void nudge() {
        lock.lock();
        try {
            wake.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private void loop() {
        lock.lock();
        try {
            while (true) {
                try {
                    Item head = queue.peek();
                    if (head == null) {
                        onWait.accept(-1);
                        wake.await();
                    } else if (head.due() - nanos.getAsLong() > 0) {
                        long delay = head.due() - nanos.getAsLong();
                        onWait.accept(delay);
                        wake.awaitNanos(delay);
                    } else {
                        queue.poll();
                        head.task().run();
                    }
                } catch (InterruptedException e) {
                    return;
                }
            }
        } finally {
            lock.unlock();
        }
    }
}
