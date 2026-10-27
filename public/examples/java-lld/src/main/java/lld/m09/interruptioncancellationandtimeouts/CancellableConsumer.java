package lld.m09.interruptioncancellationandtimeouts;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * A single consumer thread that stops when interrupted.
 *
 * <p>Cancellation policy: {@link #stop(long, TimeUnit)} interrupts the thread, and the loop
 * treats {@link InterruptedException} from {@code take()} as the signal to exit. The handler is
 * not interrupted mid-item unless it blocks itself; a handler that blocks must be
 * interruptible or the stop will take as long as the item. The thread is a named daemon and is
 * joined, so a finished {@code stop} means the thread is gone.
 *
 * <p>Thread safety: {@code processed} is atomic; the thread is created once in the constructor.
 */
public final class CancellableConsumer<T> {
    private final Thread thread;
    private final AtomicInteger processed = new AtomicInteger();
    private volatile boolean exitedByInterrupt;

    public CancellableConsumer(String name, BlockingQueue<T> source, Consumer<T> handler) {
        this.thread = new Thread(() -> loop(source, handler), name);
        this.thread.setDaemon(true);
        this.thread.start();
    }

    private void loop(BlockingQueue<T> source, Consumer<T> handler) {
        try {
            while (true) {
                T item = source.take();
                handler.accept(item);
                processed.incrementAndGet();
            }
        } catch (InterruptedException e) {
            exitedByInterrupt = true;
            Thread.currentThread().interrupt();
        }
    }

    /** Requests a stop and waits up to the timeout; returns true if the thread has ended. */
    public boolean stop(long timeout, TimeUnit unit) throws InterruptedException {
        thread.interrupt();
        thread.join(unit.toMillis(timeout));
        return !thread.isAlive();
    }

    public int processed() {
        return processed.get();
    }

    public boolean exitedByInterrupt() {
        return exitedByInterrupt;
    }
}
