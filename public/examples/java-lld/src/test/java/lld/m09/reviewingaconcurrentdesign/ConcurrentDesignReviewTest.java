package lld.m09.reviewingaconcurrentdesign;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import lld.m09.reviewingaconcurrentdesign.SafetyLevel.Level;
import lld.m09.reviewingaconcurrentdesign.demo.LeakySessionRegistry;
import lld.m09.reviewingaconcurrentdesign.demo.LockedEventBus;
import lld.m09.reviewingaconcurrentdesign.demo.RacyTokenBucket;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class ConcurrentDesignReviewTest {

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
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
    void racyBucketSpendsTheSameTokenTwice() throws Exception {
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        RacyTokenBucket bucket = new RacyTokenBucket(1, () -> rendezvous(bothChecked));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = pool.submit(bucket::tryAcquire);
            Future<Boolean> b = pool.submit(bucket::tryAcquire);
            assertTrue(a.get(10, TimeUnit.SECONDS));
            assertTrue(b.get(10, TimeUnit.SECONDS));
            assertEquals(-1, bucket.tokens());
        } finally {
            shutdown(pool);
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void tokenBucketNeverGrantsMoreThanItsCapacityUnderContention() throws Exception {
        AtomicLong clock = new AtomicLong(1_000);
        TokenBucket bucket = new TokenBucket(100, 1_000_000, clock::get);
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    int granted = 0;
                    for (int i = 0; i < 100; i++) {
                        if (bucket.tryAcquire()) {
                            granted++;
                        }
                    }
                    return granted;
                }));
            }
            int total = 0;
            for (Future<Integer> future : futures) {
                total += future.get(10, TimeUnit.SECONDS);
            }
            assertEquals(100, total);
        } finally {
            shutdown(pool);
        }
    }

    @Test
    void tokenBucketRefillsByElapsedClockTimeAndNeverBanksBeyondCapacity() {
        AtomicLong clock = new AtomicLong(5_000);
        TokenBucket bucket = new TokenBucket(2, 1_000, clock::get);
        assertTrue(bucket.tryAcquire());
        assertTrue(bucket.tryAcquire());
        assertFalse(bucket.tryAcquire());
        clock.addAndGet(1_000);
        assertTrue(bucket.tryAcquire());
        assertFalse(bucket.tryAcquire());
        clock.addAndGet(1_000_000);
        assertTrue(bucket.tryAcquire());
        assertTrue(bucket.tryAcquire());
        assertFalse(bucket.tryAcquire());
        assertThrows(IllegalArgumentException.class, () -> new TokenBucket(0, 1, clock::get));
    }

    @Test
    void leakedMutableSetLetsACallerChangeRegistryStateButTheCopyDoesNot() {
        LeakySessionRegistry leaky = new LeakySessionRegistry();
        leaky.register("s1");
        leaky.ids().clear();
        assertEquals(0, leaky.count());

        SessionRegistry safe = new SessionRegistry();
        safe.register("s1");
        Set<String> copy = safe.ids();
        assertThrows(UnsupportedOperationException.class, copy::clear);
        safe.register("s2");
        assertEquals(1, copy.size());
        assertEquals(2, safe.count());
    }

    @RepeatedTest(50)
    @Timeout(20)
    void listenerCallsUnderTheMonitorBlockSubscribersButTheOpenCallBusDoesNot() throws Exception {
        for (boolean lockedBus : new boolean[] {true, false}) {
            CountDownLatch inListener = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                java.util.function.Consumer<String> slow = e -> {
                    inListener.countDown();
                    await(release);
                };
                Runnable subscribeNoop;
                Runnable publish;
                if (lockedBus) {
                    LockedEventBus<String> bus = new LockedEventBus<>();
                    bus.subscribe(slow);
                    publish = () -> bus.publish("e");
                    subscribeNoop = () -> bus.subscribe(x -> {});
                } else {
                    EventBus<String> bus = new EventBus<>();
                    bus.subscribe(slow);
                    publish = () -> bus.publish("e");
                    subscribeNoop = () -> bus.subscribe(x -> {});
                }
                Future<?> publisher = pool.submit(publish);
                await(inListener);
                Future<?> subscriber = pool.submit(subscribeNoop);
                if (lockedBus) {
                    assertThrows(TimeoutException.class, () -> subscriber.get(20, TimeUnit.MILLISECONDS));
                    release.countDown();
                    subscriber.get(5, TimeUnit.SECONDS);
                } else {
                    subscriber.get(5, TimeUnit.SECONDS);
                    assertEquals(1, release.getCount(), "listener is still blocked; subscribe did not wait for it");
                    release.countDown();
                }
                publisher.get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
                shutdown(pool);
            }
        }
    }

    @Test
    void failingListenerDoesNotStopLaterListenersAndFirstFailureIsReported() {
        EventBus<String> bus = new EventBus<>();
        List<String> seen = new ArrayList<>();
        bus.subscribe(e -> {
            throw new IllegalStateException("first");
        });
        bus.subscribe(seen::add);
        bus.subscribe(e -> {
            throw new IllegalArgumentException("second");
        });
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> bus.publish("x"));
        assertEquals(List.of("x"), seen);
        assertEquals(1, failure.getSuppressed().length);
    }

    @Test
    void everyClassMakesAnExplicitSafetyClaimAndTheBrokenOnesAdmitIt() {
        List<Class<?>> good = List.of(TokenBucket.class, SessionRegistry.class, EventBus.class);
        List<Class<?>> broken = List.of(RacyTokenBucket.class, LeakySessionRegistry.class, LockedEventBus.class);
        for (Class<?> type : good) {
            SafetyLevel level = type.getAnnotation(SafetyLevel.class);
            assertNotNull(level, type.getSimpleName());
            assertSame(Level.THREAD_SAFE, level.value());
        }
        for (Class<?> type : broken) {
            SafetyLevel level = type.getAnnotation(SafetyLevel.class);
            assertNotNull(level, type.getSimpleName());
            assertSame(Level.NOT_THREAD_SAFE, level.value());
        }
    }
}
