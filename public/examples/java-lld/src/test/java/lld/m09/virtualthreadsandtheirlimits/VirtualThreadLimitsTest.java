package lld.m09.virtualthreadsandtheirlimits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class VirtualThreadLimitsTest {

    @Test
    @Timeout(30)
    void virtualThreadsAreDaemonUnnamedAndThousandsCanBlockAtOnce() throws Exception {
        int tasks = 1_000;
        CountDownLatch arrivals = new CountDownLatch(tasks);
        CountDownLatch gate = new CountDownLatch(1);
        AtomicBoolean virtual = new AtomicBoolean();
        AtomicBoolean daemon = new AtomicBoolean();
        AtomicReference<String> name = new AtomicReference<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            executor.submit(() -> {
                virtual.set(Thread.currentThread().isVirtual());
                daemon.set(Thread.currentThread().isDaemon());
                name.set(Thread.currentThread().getName());
            }).get(5, TimeUnit.SECONDS);
            List<Future<Integer>> futures = VirtualThreadLimits.blockOnGate(executor, tasks, arrivals, gate);
            assertTrue(arrivals.await(10, TimeUnit.SECONDS), "all 1000 tasks should be blocked at the same time");
            gate.countDown();
            long sum = 0;
            for (Future<Integer> future : futures) {
                sum += future.get(10, TimeUnit.SECONDS);
            }
            assertEquals((long) tasks * (tasks - 1) / 2, sum);
        }
        assertTrue(virtual.get());
        assertTrue(daemon.get());
        assertEquals("", name.get());
    }

    @Test
    @Timeout(30)
    void aFourThreadPlatformPoolCannotHaveMoreThanFourTasksBlockedThenDrainsAfterRelease() throws Exception {
        int tasks = 1_000;
        CountDownLatch arrivals = new CountDownLatch(tasks);
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> futures = VirtualThreadLimits.blockOnGate(pool, tasks, arrivals, gate);
            assertFalse(arrivals.await(100, TimeUnit.MILLISECONDS), "absence check: bounded wait for an arrival that cannot happen");
            assertTrue(arrivals.getCount() >= tasks - 4, "at most 4 tasks can be inside at once");
            gate.countDown();
            for (Future<Integer> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
            assertEquals(0, arrivals.getCount());
        } finally {
            gate.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    @Timeout(60)
    void semaphoreLimitsConcurrencyOfVirtualThreadsToItsPermitCount() throws Exception {
        int permits = 5;
        CyclicBarrier group = new CyclicBarrier(permits);
        VirtualThreadLimits.Limited result = VirtualThreadLimits.limited(permits, 200, () -> {
            group.await(10, TimeUnit.SECONDS);
            return null;
        });
        assertEquals(200, result.completed());
        assertEquals(permits, result.maxInside());
    }

    @Test
    @Timeout(120)
    void monitorPinningStarvesAOneCarrierSchedulerOnJdk21AndNotOnJdk24Plus() throws Exception {
        int feature = Runtime.version().feature();
        assumeTrue(feature == 21 || feature >= 24, "pinning behavior is only asserted for JDK 21 and 24+");
        Path classes;
        try {
            classes = Path.of(PinningProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (Exception e) {
            throw new IOException("cannot locate compiled classes", e);
        }
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        ProcessBuilder builder = new ProcessBuilder(
                java.toString(),
                "-Djdk.virtualThreadScheduler.parallelism=1",
                "-Djdk.virtualThreadScheduler.maxPoolSize=1",
                "-cp",
                classes.toString(),
                PinningProbe.class.getName());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output;
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "probe JVM did not exit in time");
            output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
        assertEquals(0, process.exitValue(), output);
        if (feature == 21) {
            assertTrue(output.contains("PROBE starved"), output);
        } else {
            assertTrue(output.contains("PROBE progressed"), output);
        }
    }
}
