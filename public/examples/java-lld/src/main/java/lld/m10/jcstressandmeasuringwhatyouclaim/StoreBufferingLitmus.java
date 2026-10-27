package lld.m10.jcstressandmeasuringwhatyouclaim;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A hand-written store-buffering litmus test in plain Java; a teaching probe, not jcstress.
 *
 * <p>Two threads each write one variable, then read the other: thread 1 does {@code x = 1; r1 = y},
 * thread 2 does {@code y = 1; r2 = x}. With {@code volatile} fields all accesses are
 * synchronization actions in one total order consistent with program order (JLS 17.4.4,
 * 17.4.5), so {@code (r1, r2) == (0, 0)} is impossible. With plain fields the Java memory model
 * permits it. A run that never shows it does not prove it is forbidden for plain fields, and a
 * plain-field run is only reported, never asserted.
 *
 * <p>To make the two bodies overlap, both threads meet at a bounded spin handshake (a shared
 * counter; the spin is capped at {@link #MAX_SPINS} and fails loudly beyond it) and then run the
 * body immediately. A blocking barrier alone was measured to release the threads too far apart:
 * neither (1,1) nor (0,0) appeared, so a "no forbidden outcome" result would have said nothing.
 * After the bodies, a {@link CyclicBarrier} whose action records the outcome and resets the
 * variables runs once both threads have arrived; the action therefore sees both threads' writes
 * to {@code r1} and {@code r2}. Barrier waits are bounded.
 *
 * <p>Thread safety: each {@link #run} call builds its own state and threads.
 */
public final class StoreBufferingLitmus {
    private StoreBufferingLitmus() {}

    static final long MAX_SPINS = 200_000_000L;

    private static final class PlainCells {
        int x;
        int y;
        int r1;
        int r2;
    }

    private static final class VolatileCells {
        volatile int x;
        volatile int y;
        int r1; // written by one thread, read in the barrier action after both arrive
        int r2;
    }

    /** Keys look like {@code "r1=0,r2=1"}; values are counts. */
    public static Map<String, Long> run(boolean volatileFields, int iterations) {
        long[] counts = new long[4];
        PlainCells plain = new PlainCells();
        VolatileCells vol = new VolatileCells();
        AtomicInteger arrivals = new AtomicInteger();
        CyclicBarrier end = new CyclicBarrier(2, () -> {
            int r1 = volatileFields ? vol.r1 : plain.r1;
            int r2 = volatileFields ? vol.r2 : plain.r2;
            counts[r1 * 2 + r2]++;
            plain.x = 0;
            plain.y = 0;
            vol.x = 0;
            vol.y = 0;
        });
        ExecutorService pool = Executors.newFixedThreadPool(2, daemonThreads());
        try {
            Future<?> first = pool.submit(() -> loop(iterations, arrivals, end, () -> {
                if (volatileFields) {
                    vol.x = 1;
                    vol.r1 = vol.y;
                } else {
                    plain.x = 1;
                    plain.r1 = plain.y;
                }
            }));
            Future<?> second = pool.submit(() -> loop(iterations, arrivals, end, () -> {
                if (volatileFields) {
                    vol.y = 1;
                    vol.r2 = vol.x;
                } else {
                    plain.y = 1;
                    plain.r2 = plain.x;
                }
            }));
            first.get(60, TimeUnit.SECONDS);
            second.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("litmus run failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } finally {
            pool.shutdownNow();
            try {
                pool.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Map<String, Long> outcomes = new LinkedHashMap<>();
        for (int r1 = 0; r1 <= 1; r1++) {
            for (int r2 = 0; r2 <= 1; r2++) {
                outcomes.put("r1=" + r1 + ",r2=" + r2, counts[r1 * 2 + r2]);
            }
        }
        return outcomes;
    }

    private static void loop(int iterations, AtomicInteger arrivals, CyclicBarrier end, Runnable body) {
        try {
            for (int i = 0; i < iterations; i++) {
                int target = 2 * (i + 1);
                arrivals.incrementAndGet();
                long spins = 0;
                while (arrivals.get() < target) {
                    if (++spins > MAX_SPINS) {
                        throw new IllegalStateException("partner thread never arrived at iteration " + i);
                    }
                    Thread.onSpinWait();
                }
                body.run();
                end.await(10, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (BrokenBarrierException | TimeoutException e) {
            throw new IllegalStateException("barrier failed", e);
        }
    }

    private static ThreadFactory daemonThreads() {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "litmus-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Manual run: prints counts for both variants. Machine-specific; not an assertion. */
    public static void main(String[] args) {
        int iterations = args.length > 0 ? Integer.parseInt(args[0]) : 200_000;
        System.out.println("java=" + Runtime.version().feature() + " cpus=" + Runtime.getRuntime().availableProcessors()
                + " iterations=" + iterations);
        System.out.println("volatile: " + run(true, iterations));
        System.out.println("plain:    " + run(false, iterations));
    }
}
