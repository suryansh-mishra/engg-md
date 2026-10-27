package lld.cases.cache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.cases.cache.demo.LoaderUnderLockCache;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BoundedCacheTest {
    private static final long TTL = 100;

    private final FakeTicker ticker = new FakeTicker();

    private BoundedCache<String, Integer> cache(int max) {
        return new BoundedCache<>(max, TTL, ticker, CacheEvents.none());
    }

    @Test
    void evictsTheLeastRecentlyUsedEntryOnOverflow() {
        BoundedCache<String, Integer> cache = cache(3);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("c", 3);
        assertEquals(1, cache.getIfPresent("a"));

        cache.put("d", 4);

        assertNull(cache.getIfPresent("b"), "b was least recently used");
        assertEquals(List.of("c", "a", "d"), cache.keysLeastRecentFirst());
        assertEquals(3, cache.size());
        assertEquals(1, cache.stats().capacityEvictions());
    }

    @Test
    void entryExpiresExactlyAtTheTtlBoundaryAndReadsDoNotExtendIt() {
        BoundedCache<String, Integer> cache = cache(2);
        cache.put("a", 1);

        ticker.advance(TTL - 1);
        assertEquals(1, cache.getIfPresent("a"), "one tick before the deadline");
        ticker.advance(1);
        assertNull(cache.getIfPresent("a"), "expired when now - written == ttl");
        assertEquals(1, cache.stats().expirations());
        assertEquals(0, cache.size());
    }

    @Test
    void rewritingRestartsTheClockAndPurgeRemovesOnlyExpired() {
        BoundedCache<String, Integer> cache = cache(5);
        cache.put("old", 1);
        ticker.advance(60);
        cache.put("new", 2);
        ticker.advance(60);

        assertEquals(1, cache.purgeExpired());
        assertEquals(List.of("new"), cache.keysLeastRecentFirst());
        cache.put("new", 3);
        ticker.advance(99);
        assertEquals(3, cache.getIfPresent("new"));
    }

    /** Reference model: a plain list, least recently used first. Expired entries linger until touched, as in the cache. */
    private static final class Model {
        record Slot(int key, int value, long written) { }

        final List<Slot> slots = new ArrayList<>();

        void put(int key, int value, long now, int max) {
            slots.removeIf(slot -> slot.key() == key);
            slots.add(new Slot(key, value, now));
            while (slots.size() > max) {
                slots.remove(0);
            }
        }

        Integer get(int key, long now) {
            Slot found = slots.stream().filter(slot -> slot.key() == key).findFirst().orElse(null);
            if (found == null) {
                return null;
            }
            slots.remove(found);
            if (now - found.written() >= TTL) {
                return null;
            }
            slots.add(found);
            return found.value();
        }

        boolean invalidate(int key) {
            return slots.removeIf(slot -> slot.key() == key);
        }
    }

    @Test
    void seededModelComparisonAgainstAReferenceImplementation() {
        long seed = 99L;
        SplittableRandom random = new SplittableRandom(seed);
        int max = 4;
        BoundedCache<Integer, Integer> cache = new BoundedCache<>(max, TTL, ticker, CacheEvents.none());
        Model model = new Model();
        long now = 0;
        for (int step = 0; step < 3000; step++) {
            String context = "seed=" + seed + " step=" + step;
            int key = random.nextInt(7);
            switch (random.nextInt(4)) {
                case 0 -> {
                    int value = random.nextInt(1000);
                    cache.put(key, value);
                    model.put(key, value, now, max);
                }
                case 1 -> assertEquals(model.get(key, now), cache.getIfPresent(key), context);
                case 2 -> assertEquals(model.invalidate(key), cache.invalidate(key), context);
                default -> {
                    long delta = random.nextInt(40);
                    ticker.advance(delta);
                    now += delta;
                }
            }
            assertTrue(cache.size() <= max, context);
            assertEquals(model.slots.stream().map(Model.Slot::key).toList(), cache.keysLeastRecentFirst(), context);
        }
    }

    @Test
    @Timeout(30)
    void concurrentCallersForOneKeyShareASingleLoad() throws Exception {
        int callers = 6;
        CountDownLatch followersJoined = new CountDownLatch(callers - 1);
        CacheEvents<String> events = new CacheEvents<>() {
            @Override
            public void followerJoined(String key) {
                followersJoined.countDown();
            }
        };
        BoundedCache<String, Integer> cache = new BoundedCache<>(10, TTL, ticker, events);
        AtomicInteger loads = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(pool.submit(() -> cache.getOrCompute("k", key -> {
                    loads.incrementAndGet();
                    await(followersJoined);
                    return 42;
                })));
            }
            for (Future<Integer> result : results) {
                assertEquals(42, result.get(10, TimeUnit.SECONDS));
            }
            assertEquals(1, loads.get());
            assertEquals(0, cache.inFlightCount());
            assertEquals(1, cache.stats().loads());
            assertEquals(42, cache.getIfPresent("k"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void aSlowLoaderForOneKeyDoesNotBlockOtherKeys() throws Exception {
        BoundedCache<String, Integer> cache = cache(10);
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> slow = pool.submit(() -> cache.getOrCompute("slow", key -> {
                loading.countDown();
                await(release);
                return 1;
            }));
            await(loading);

            cache.put("other", 2);
            assertEquals(2, cache.getIfPresent("other"));
            assertEquals(7, cache.getOrCompute("fast", key -> 7));
            assertEquals(1, cache.inFlightCount());

            release.countDown();
            assertEquals(1, slow.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void loaderMayCallBackIntoTheCacheBecauseNoLockIsHeld() {
        BoundedCache<String, Integer> cache = cache(10);
        cache.put("dep", 5);

        int value = cache.getOrCompute("k", key -> cache.getIfPresent("dep") + 1);

        assertEquals(6, value);
    }

    @Test
    @Timeout(30)
    void aFailedLoadIsSharedByFollowersNotCachedAndRetriedNextTime() throws Exception {
        CountDownLatch followerJoined = new CountDownLatch(1);
        CacheEvents<String> events = new CacheEvents<>() {
            @Override
            public void followerJoined(String key) {
                followerJoined.countDown();
            }
        };
        BoundedCache<String, Integer> cache = new BoundedCache<>(10, TTL, ticker, events);
        IllegalStateException boom = new IllegalStateException("backend down");
        CountDownLatch leaderRunning = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> leader = pool.submit(() -> cache.getOrCompute("k", key -> {
                leaderRunning.countDown();
                await(followerJoined);
                throw boom;
            }));
            await(leaderRunning);
            Future<Integer> follower = pool.submit(() -> cache.getOrCompute("k", key -> {
                throw new AssertionError("a follower must never run the loader");
            }));

            CacheLoadException leaderFailure = failure(leader);
            CacheLoadException followerFailure = failure(follower);
            assertSame(boom, leaderFailure.getCause());
            assertSame(boom, followerFailure.getCause());
            assertEquals("k", followerFailure.key());
            assertEquals(0, cache.inFlightCount());
            assertNull(cache.getIfPresent("k"), "failures are not cached");
            assertEquals(1, cache.stats().loadFailures());

            assertEquals(9, cache.getOrCompute("k", key -> 9), "the next call retries");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void anErrorFromTheLoaderPropagatesAndStillCleansUpTheInFlightEntry() {
        BoundedCache<String, Integer> cache = cache(10);
        LinkageError error = new LinkageError("broken class");

        LinkageError thrown = assertThrows(LinkageError.class, () -> cache.getOrCompute("k", key -> {
            throw error;
        }));

        assertSame(error, thrown);
        assertEquals(0, cache.inFlightCount());
        assertEquals(3, cache.getOrCompute("k", key -> 3));
    }

    @Test
    void aNullLoadResultIsAFailureAndIsNotCached() {
        BoundedCache<String, Integer> cache = cache(10);

        CacheLoadException failure = assertThrows(CacheLoadException.class, () -> cache.getOrCompute("k", key -> null));

        assertInstanceOf(NullPointerException.class, failure.getCause());
        assertEquals(0, cache.size());
        assertEquals(0, cache.inFlightCount());
    }

    @Test
    @Timeout(30)
    void invalidateDuringALoadStopsTheStaleResultFromBeingInserted() throws Exception {
        BoundedCache<String, Integer> cache = cache(10);
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> load = pool.submit(() -> cache.getOrCompute("k", key -> {
                loading.countDown();
                await(release);
                return 1;
            }));
            await(loading);

            assertFalse(cache.invalidate("k"), "nothing cached yet, but the in-flight load is detached");
            release.countDown();

            assertEquals(1, load.get(10, TimeUnit.SECONDS), "the caller still gets the value it waited for");
            assertNull(cache.getIfPresent("k"), "but the possibly stale value was not stored");
            assertEquals(0, cache.inFlightCount());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void aFollowerInterruptedWhileWaitingRestoresTheFlagAndFails() throws Exception {
        CountDownLatch followerJoined = new CountDownLatch(1);
        CacheEvents<String> events = new CacheEvents<>() {
            @Override
            public void followerJoined(String key) {
                followerJoined.countDown();
            }
        };
        BoundedCache<String, Integer> cache = new BoundedCache<>(10, TTL, ticker, events);
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Object> observed = new CopyOnWriteArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            pool.submit(() -> cache.getOrCompute("k", key -> {
                loading.countDown();
                await(release);
                return 1;
            }));
            await(loading);
            Thread follower = new Thread(() -> {
                try {
                    cache.getOrCompute("k", key -> 2);
                } catch (CacheLoadException e) {
                    observed.add(e.getCause());
                    observed.add(Thread.currentThread().isInterrupted());
                }
            });
            follower.start();
            await(followerJoined);
            follower.interrupt();
            follower.join(10_000);

            assertFalse(follower.isAlive());
            assertInstanceOf(InterruptedException.class, observed.get(0));
            assertEquals(true, observed.get(1));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void loadingUnderTheCacheMonitorBlocksUnrelatedKeysWhichIsTheFlawTheRealCacheAvoids() throws Exception {
        LoaderUnderLockCache<String, Integer> flawed = new LoaderUnderLockCache<>();
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> slow = pool.submit(() -> flawed.get("slow", key -> {
                loading.countDown();
                await(release);
                return 1;
            }));
            await(loading);
            Thread unrelated = new Thread(() -> flawed.get("fast", key -> 2));
            unrelated.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (unrelated.getState() != Thread.State.BLOCKED && System.nanoTime() - deadline < 0) {
                Thread.onSpinWait();
            }
            assertEquals(Thread.State.BLOCKED, unrelated.getState(), "another key is stuck behind the slow load");

            release.countDown();
            assertEquals(1, slow.get(10, TimeUnit.SECONDS));
            unrelated.join(10_000);
            assertFalse(unrelated.isAlive());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void racingCallersNeverRunTheLoaderTwiceAndNeverExceedTheBound() throws Exception {
        BoundedCache<Integer, Integer> cache = new BoundedCache<>(4, TTL, ticker, CacheEvents.none());
        int threads = 8;
        AtomicInteger[] loadsPerKey = {new AtomicInteger(), new AtomicInteger(), new AtomicInteger()};
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int offset = t;
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 30; i++) {
                        int key = (i + offset) % 3;
                        assertEquals(key * 10, cache.getOrCompute(key, k -> {
                            loadsPerKey[k].incrementAndGet();
                            return k * 10;
                        }));
                        assertTrue(cache.size() <= 4);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
            for (AtomicInteger loads : loadsPerKey) {
                assertEquals(1, loads.get(), "ttl never elapses on the fake ticker, capacity is not exceeded");
            }
            assertEquals(0, cache.inFlightCount());
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void concurrentPutsAndReadsKeepSizeWithinCapacity() throws Exception {
        BoundedCache<Integer, Integer> cache = new BoundedCache<>(3, TTL, ticker, CacheEvents.none());
        int threads = 6;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int seed = t;
                futures.add(pool.submit(() -> {
                    SplittableRandom random = new SplittableRandom(seed);
                    start.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 100; i++) {
                        int key = random.nextInt(10);
                        if (random.nextBoolean()) {
                            cache.put(key, key);
                        } else {
                            Integer value = cache.getIfPresent(key);
                            assertTrue(value == null || value == key);
                        }
                        assertTrue(cache.size() <= 3);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
            assertTrue(cache.size() <= 3);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static CacheLoadException failure(Future<Integer> future) throws Exception {
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            return assertInstanceOf(CacheLoadException.class, e.getCause());
        }
        throw new AssertionError("expected a failure");
    }
}
