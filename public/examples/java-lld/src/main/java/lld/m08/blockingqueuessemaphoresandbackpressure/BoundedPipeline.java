package lld.m08.blockingqueuessemaphoresandbackpressure;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * A bounded producer-consumer pipeline: a fixed number of worker threads drain an
 * {@link ArrayBlockingQueue} of fixed capacity.
 *
 * <p>Backpressure is the bounded queue plus a timed {@link #offer}: when the queue is full the
 * producer is told {@code false} after its timeout and must decide what to do (retry, shed, fail
 * the caller). Shutdown uses one poison pill per worker; a worker that sees a pill returns. A
 * handler exception is counted and does not kill the worker. {@link BlockingQueue} has no close
 * method, which is why the pill is needed.
 *
 * <p>Thread safety: {@code offer} may be called from many threads. {@link #close} should be
 * called after the producers have finished; any element that was enqueued behind the pills is
 * returned to the caller instead of being silently dropped. Workers are daemon threads with
 * names, and {@code close} joins them.
 */
public final class BoundedPipeline<T> {
    private static final Object POISON = new Object();

    private final BlockingQueue<Object> queue;
    private final List<Thread> workers = new ArrayList<>();
    private final AtomicInteger failures = new AtomicInteger();
    private volatile boolean accepting = true;

    public BoundedPipeline(int capacity, int workerCount, Consumer<T> handler) {
        Objects.requireNonNull(handler, "handler");
        if (capacity <= 0 || workerCount <= 0) {
            throw new IllegalArgumentException("capacity and workerCount must be positive");
        }
        this.queue = new ArrayBlockingQueue<>(capacity);
        for (int i = 0; i < workerCount; i++) {
            Thread worker = new Thread(() -> runWorker(handler), "pipeline-worker-" + i);
            worker.setDaemon(true);
            workers.add(worker);
            worker.start();
        }
    }

    @SuppressWarnings("unchecked")
    private void runWorker(Consumer<T> handler) {
        while (true) {
            Object next;
            try {
                next = queue.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (next == POISON) {
                return;
            }
            try {
                handler.accept((T) next);
            } catch (RuntimeException e) {
                failures.incrementAndGet();
            }
        }
    }

    /** Returns false if the queue stayed full for the whole timeout or the pipeline is closed. */
    public boolean offer(T item, long timeout, TimeUnit unit) throws InterruptedException {
        Objects.requireNonNull(item, "item");
        if (!accepting) {
            return false;
        }
        return queue.offer(item, timeout, unit);
    }

    public int queued() {
        return queue.size();
    }

    public int remainingCapacity() {
        return queue.remainingCapacity();
    }

    public int handlerFailures() {
        return failures.get();
    }

    /**
     * Stops accepting, lets the workers drain what is already queued, and joins them.
     *
     * @return elements that were still queued after every worker had stopped (normally empty)
     */
    @SuppressWarnings("unchecked")
    public List<T> close(long timeout, TimeUnit unit) throws InterruptedException {
        accepting = false;
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        for (int i = 0; i < workers.size(); i++) {
            long left = deadline - System.nanoTime();
            if (!queue.offer(POISON, Math.max(left, 0L), TimeUnit.NANOSECONDS)) {
                throw new IllegalStateException("workers did not drain in time");
            }
        }
        for (Thread worker : workers) {
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            worker.join(Math.max(left, 1L));
            if (worker.isAlive()) {
                throw new IllegalStateException("worker " + worker.getName() + " did not stop");
            }
        }
        List<T> leftover = new ArrayList<>();
        Object item;
        while ((item = queue.poll()) != null) {
            if (item != POISON) {
                leftover.add((T) item);
            }
        }
        return leftover;
    }
}
