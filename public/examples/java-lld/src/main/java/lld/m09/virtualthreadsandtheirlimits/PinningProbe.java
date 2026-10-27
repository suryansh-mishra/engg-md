package lld.m09.virtualthreadsandtheirlimits;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Entry point run in a CHILD JVM by the test, to observe monitor pinning on whichever JDK runs it.
 *
 * <p>The child is started with {@code -Djdk.virtualThreadScheduler.parallelism=1} and
 * {@code -Djdk.virtualThreadScheduler.maxPoolSize=1}, so the virtual-thread scheduler has exactly
 * one carrier thread and may not add another. Virtual thread A blocks inside a {@code synchronized}
 * block waiting for a latch; virtual thread B, which needs a carrier, releases that latch.
 *
 * <ul>
 *   <li>If A stays mounted while it waits (pinned), B can never run, A's bounded wait times out,
 *       and the program prints {@code PROBE starved}.
 *   <li>If A unmounts while waiting, B runs, and the program prints {@code PROBE progressed}.
 * </ul>
 *
 * <p>JEP 444 (JDK 21) documents pinning inside {@code synchronized}; JEP 491 (delivered in JDK 24)
 * removes it for monitors. The program makes no timing claims: the only waits are a 2-second
 * bound on A and a join with a bound.
 */
public final class PinningProbe {
    private PinningProbe() {}

    public static void main(String[] args) throws Exception {
        Object monitor = new Object();
        CountDownLatch aInsideMonitor = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        boolean[] aSawRelease = new boolean[1];

        Thread a = Thread.ofVirtual().name("probe-a").start(() -> {
            synchronized (monitor) {
                aInsideMonitor.countDown();
                try {
                    aSawRelease[0] = release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        if (!aInsideMonitor.await(10, TimeUnit.SECONDS)) {
            System.out.println("PROBE error: A never entered the monitor");
            return;
        }
        Thread b = Thread.ofVirtual().name("probe-b").start(release::countDown);
        a.join(10_000);
        b.join(10_000);
        System.out.println("PROBE " + (aSawRelease[0] ? "progressed" : "starved")
                + " java=" + Runtime.version().feature());
    }
}
