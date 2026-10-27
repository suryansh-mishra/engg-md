package lld.m08.volatilefinalfieldsandsafepublication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lld.m08.volatilefinalfieldsandsafepublication.demo.EscapingRegistration;
import lld.m08.volatilefinalfieldsandsafepublication.demo.RacyDcl;
import lld.m08.volatilefinalfieldsandsafepublication.demo.VolatileCounter;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class VolatilePublicationTest {
    private static final class Plain {
        final int x;
        final int y;

        Plain(int v) {
            this.x = v;
            this.y = v;
        }
    }

    private static void rendezvous(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void shutdown(ExecutorService pool) throws InterruptedException {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void volatileCounterLosesAnUpdateBecauseIncrementIsReadThenWrite() throws Exception {
        CyclicBarrier bothRead = new CyclicBarrier(2);
        VolatileCounter counter = new VolatileCounter(() -> rendezvous(bothRead));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> a = pool.submit(counter::increment);
            Future<?> b = pool.submit(counter::increment);
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
            assertEquals(1, counter.get());
        } finally {
            shutdown(pool);
        }
    }

    @Test
    void escapingConstructorLetsALaterReaderSeeDefaultsInFinalFields() {
        AtomicReference<String> seenName = new AtomicReference<>("unset");
        AtomicInteger seenPort = new AtomicInteger(-1);
        EscapingRegistration built = new EscapingRegistration(early -> {
            seenName.set(early.name());
            seenPort.set(early.port());
        });
        assertNull(seenName.get());
        assertEquals(0, seenPort.get());
        assertEquals("orders", built.name());
        assertEquals(8080, built.port());
    }

    @Test
    void factoryPublishesRegistrationOnlyAfterConstruction() {
        AtomicReference<String> seenName = new AtomicReference<>();
        Registration built = Registration.create("orders", 8080, r -> seenName.set(r.name()));
        assertEquals("orders", seenName.get());
        assertEquals(8080, built.port());
    }

    @Test
    @Timeout(20)
    void flagWriteHappensBeforeFlagReadSoEarlierPlainWriteIsVisible() throws Exception {
        class Box {
            int data;
            volatile boolean ready;
        }
        Box box = new Box();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> reader = pool.submit(() -> {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!box.ready && System.nanoTime() < deadline) {
                    Thread.onSpinWait();
                }
                return box.ready ? box.data : -1;
            });
            box.data = 42;
            box.ready = true;
            assertEquals(42, reader.get(10, TimeUnit.SECONDS));
        } finally {
            shutdown(pool);
        }
    }

    @Test
    @Timeout(20)
    void racilyPublishedObjectWithFinalFieldsIsNeverSeenHalfBuilt() throws Exception {
        // Allowed outcomes: null or a fully built object. This bounded run is evidence, not proof.
        class Slot {
            Plain shared;
        }
        Slot slot = new Slot();
        int rounds = 200_000;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = pool.submit(() -> {
                for (int i = 1; i <= rounds; i++) {
                    slot.shared = new Plain(i);
                }
            });
            int torn = 0;
            for (int i = 0; i < rounds; i++) {
                Plain seen = slot.shared;
                if (seen != null && seen.x != seen.y) {
                    torn++;
                }
            }
            writer.get(10, TimeUnit.SECONDS);
            assertEquals(0, torn);
        } finally {
            shutdown(pool);
        }
    }

    @Test
    @Timeout(20)
    void everyLazyVariantRunsItsFactoryOnceUnderContention() throws Exception {
        int threads = 8;
        AtomicInteger dclCalls = new AtomicInteger();
        AtomicInteger syncCalls = new AtomicInteger();
        AtomicInteger racyCalls = new AtomicInteger();
        LazyInit.VolatileDcl<Object> dcl = new LazyInit.VolatileDcl<>(() -> {
            dclCalls.incrementAndGet();
            return new Object();
        });
        LazyInit.Synchronized<Object> sync = new LazyInit.Synchronized<>(() -> {
            syncCalls.incrementAndGet();
            return new Object();
        });
        RacyDcl<Object> racy = new RacyDcl<>(() -> {
            racyCalls.incrementAndGet();
            return new Object();
        });
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Object[]>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    rendezvous(start);
                    return new Object[] {dcl.get(), sync.get(), LazyInit.Holder.get(), racy.get()};
                }));
            }
            Object[] first = results.get(0).get(10, TimeUnit.SECONDS);
            for (Future<Object[]> result : results) {
                Object[] r = result.get(10, TimeUnit.SECONDS);
                for (int k = 0; k < r.length; k++) {
                    assertSame(first[k], r[k]);
                }
            }
        } finally {
            shutdown(pool);
        }
        assertEquals(1, dclCalls.get());
        assertEquals(1, syncCalls.get());
        assertEquals(1, LazyInit.HolderSource.created());
        // RacyDcl still creates once: the monitor protects creation; the unsafe part is publication.
        assertEquals(1, racyCalls.get());
    }

    @Test
    void sequentialCallsReuseTheFirstInstance() {
        AtomicInteger calls = new AtomicInteger();
        Supplier<String> factory = () -> "v" + calls.incrementAndGet();
        LazyInit.VolatileDcl<String> lazy = new LazyInit.VolatileDcl<>(factory);
        assertEquals("v1", lazy.get());
        assertEquals("v1", lazy.get());
    }
}
