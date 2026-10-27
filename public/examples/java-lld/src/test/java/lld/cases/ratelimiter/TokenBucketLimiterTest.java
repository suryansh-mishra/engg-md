package lld.cases.ratelimiter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lld.cases.ratelimiter.demo.WallClockBucket;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class TokenBucketLimiterTest {
    private final FakeTicker ticker = new FakeTicker();

    private TokenBucketLimiter<String> limiter(long capacity, long refill, long period, int maxKeys) {
        return new TokenBucketLimiter<>(capacity, refill, period, maxKeys, ticker);
    }

    @Test
    void burstsUpToCapacityThenDeniesWithAnExactRetryHint() {
        TokenBucketLimiter<String> limiter = limiter(3, 2, 10, 4);

        for (int i = 2; i >= 0; i--) {
            Decision decision = limiter.tryAcquire("k");
            assertTrue(decision.allowed());
            assertEquals(i, decision.remaining());
        }
        Decision denied = limiter.tryAcquire("k");
        assertFalse(denied.allowed());
        assertEquals(0, denied.remaining());
        assertEquals(10, denied.retryAfterNanos());

        ticker.advance(4);
        assertEquals(6, limiter.tryAcquire("k").retryAfterNanos(), "hint shrinks as time passes");
        ticker.advance(6);
        Decision refilled = limiter.tryAcquire("k");
        assertTrue(refilled.allowed());
        assertEquals(1, refilled.remaining(), "two tokens per period, one consumed");
    }

    @Test
    void thePartialPeriodRemainderIsKeptNotDiscarded() {
        TokenBucketLimiter<String> limiter = limiter(10, 1, 10, 4);
        limiter.tryAcquire("k", 10);

        ticker.advance(15);
        assertTrue(limiter.tryAcquire("k").allowed());
        assertFalse(limiter.tryAcquire("k").allowed());
        ticker.advance(5);
        assertTrue(limiter.tryAcquire("k").allowed(), "the 5 left over from the first 15 completes a second period");
    }

    @Test
    void multiPermitRequestsAreAllOrNothingAndValidated() {
        TokenBucketLimiter<String> limiter = limiter(5, 1, 100, 4);

        assertTrue(limiter.tryAcquire("k", 3).allowed());
        Decision denied = limiter.tryAcquire("k", 3);
        assertFalse(denied.allowed());
        assertEquals(2, denied.remaining(), "a denied request consumes nothing");
        assertEquals(100, denied.retryAfterNanos());
        assertThrows(IllegalArgumentException.class, () -> limiter.tryAcquire("k", 6));
        assertThrows(IllegalArgumentException.class, () -> limiter.tryAcquire("k", 0));
        assertThrows(IllegalArgumentException.class, () -> new TokenBucketLimiter<String>(0, 1, 1, 1, ticker));
    }

    /** Period-by-period reference: a deliberately different algorithm from the closed-form refill. */
    private static final class Model {
        final long capacity;
        final long refill;
        final long period;
        long tokens;
        long last;

        Model(long capacity, long refill, long period, long now) {
            this.capacity = capacity;
            this.refill = refill;
            this.period = period;
            this.tokens = capacity;
            this.last = now;
        }

        boolean acquire(long permits, long now) {
            if (tokens >= capacity) {
                last = now;
            }
            while (now - last >= period) {
                tokens = Math.min(capacity, tokens + refill);
                last += period;
                if (tokens >= capacity) {
                    last = now;
                }
            }
            if (tokens < permits) {
                return false;
            }
            tokens -= permits;
            return true;
        }
    }

    @Test
    void seededWorkloadMatchesTheReferenceModelAndNeverExceedsTheTheoreticalBound() {
        long seed = 31337L;
        SplittableRandom random = new SplittableRandom(seed);
        long capacity = 7;
        long refill = 3;
        long period = 11;
        TokenBucketLimiter<String> limiter = limiter(capacity, refill, period, 2);
        Model model = new Model(capacity, refill, period, 0);
        long admitted = 0;
        long now = 0;
        for (int step = 0; step < 5000; step++) {
            String context = "seed=" + seed + " step=" + step + " now=" + now;
            now += random.nextInt(8);
            ticker.advance(now - ticker.nanos());
            long permits = 1 + random.nextInt((int) capacity);
            boolean expected = model.acquire(permits, now);
            Decision decision = limiter.tryAcquire("k", permits);
            assertEquals(expected, decision.allowed(), context);
            if (decision.allowed()) {
                admitted += permits;
            }
            assertTrue(decision.remaining() >= 0 && decision.remaining() <= capacity, context);
            assertTrue(admitted <= capacity + refill * (now / period), context);
        }
    }

    @Test
    void hugeLimitsAndJumpsSaturateInsteadOfOverflowing() {
        TokenBucketLimiter<String> limiter = limiter(Long.MAX_VALUE, Long.MAX_VALUE / 2, 1, 2);
        assertTrue(limiter.tryAcquire("k", Long.MAX_VALUE).allowed());

        ticker.advance(1);
        assertEquals(Long.MAX_VALUE / 2, limiter.tryAcquire("k", 1).remaining() + 1);
        ticker.advance(Long.MAX_VALUE / 2);
        Decision afterLongIdle = limiter.tryAcquire("k", 1);
        assertTrue(afterLongIdle.allowed());
        assertEquals(Long.MAX_VALUE - 1, afterLongIdle.remaining(), "saturated at capacity, then one consumed");

        TokenBucketLimiter<String> slow = limiter(Long.MAX_VALUE, 1, Long.MAX_VALUE, 2);
        assertTrue(slow.tryAcquire("k", Long.MAX_VALUE).allowed());
        assertEquals(Long.MAX_VALUE, slow.tryAcquire("k", Long.MAX_VALUE).retryAfterNanos(),
                "a wait that does not fit in a long is reported as Long.MAX_VALUE");
    }

    @Test
    void elapsedTimeSurvivesTheMonotonicTickerWrappingAround() {
        FakeTicker nearOverflow = new FakeTicker(Long.MAX_VALUE - 5);
        TokenBucketLimiter<String> limiter = new TokenBucketLimiter<>(2, 1, 10, 2, nearOverflow);
        limiter.tryAcquire("k", 2);

        nearOverflow.advance(12);

        assertTrue(nearOverflow.nanos() < 0, "the tick counter wrapped");
        assertTrue(limiter.tryAcquire("k").allowed(), "12 ticks elapsed across the wrap, one period credited");
        assertFalse(limiter.tryAcquire("k").allowed());
    }

    @Test
    void aTickerThatGoesBackwardsDoesNotCreateOrDestroyTokens() {
        TokenBucketLimiter<String> limiter = limiter(2, 1, 10, 2);
        ticker.advance(100);
        limiter.tryAcquire("k", 2);

        ticker.advance(-50);

        assertFalse(limiter.tryAcquire("k").allowed());
    }

    @Test
    void evictionDropsFullBucketsOnlyAndNeverResetsADrainedKey() {
        TokenBucketLimiter<String> limiter = limiter(3, 1, 10, 2);
        limiter.tryAcquire("busy", 3);
        limiter.tryAcquire("idle", 1);
        ticker.advance(10);
        assertEquals(2, limiter.trackedKeys());

        assertTrue(limiter.tryAcquire("newcomer").allowed());

        assertEquals(2, limiter.trackedKeys());
        Decision busy = limiter.tryAcquire("busy", 3);
        assertFalse(busy.allowed(), "busy refilled one token in 10ns, not the three a reset would give");
        assertEquals(1, busy.remaining());
    }

    @Test
    void whenNothingIsEvictableANewKeyFailsClosedUntilABucketRefills() {
        TokenBucketLimiter<String> limiter = limiter(2, 1, 10, 2);
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");

        assertThrows(TooManyKeysException.class, () -> limiter.tryAcquire("c"));
        assertEquals(2, limiter.trackedKeys());

        ticker.advance(10);
        assertTrue(limiter.tryAcquire("c").allowed(), "a and b are full again, so one can be evicted");
        assertEquals(2, limiter.trackedKeys());
    }

    @Test
    void fixedWindowAllowsADoubleBurstAcrossTheBoundaryWhichTheBucketDoesNot() {
        FixedWindowCounter window = new FixedWindowCounter(10, 100, ticker);
        TokenBucketLimiter<String> bucket = limiter(10, 10, 100, 2);
        int windowAdmitted = 0;
        int bucketAdmitted = 0;

        ticker.advance(99);
        for (int i = 0; i < 10; i++) {
            windowAdmitted += window.tryAcquire() ? 1 : 0;
            bucketAdmitted += bucket.tryAcquire("k").allowed() ? 1 : 0;
        }
        ticker.advance(1);
        for (int i = 0; i < 10; i++) {
            windowAdmitted += window.tryAcquire() ? 1 : 0;
            bucketAdmitted += bucket.tryAcquire("k").allowed() ? 1 : 0;
        }

        assertEquals(20, windowAdmitted, "two full windows' worth inside two ticks");
        assertEquals(10, bucketAdmitted, "bucket bound: capacity 10 + 10 * floor(1 tick / 100) periods");
    }

    @Test
    void aWallClockBucketIsLockedOutByABackwardsClockStepWhileTheTickerBucketIsNot() {
        long[] wall = {1_000_000};
        WallClockBucket flawed = new WallClockBucket(5, 1, () -> wall[0]);
        assertTrue(flawed.tryAcquire());

        wall[0] -= 3_600_000;

        assertFalse(flawed.tryAcquire());
        assertTrue(flawed.tokens() < -3_000_000, "negative elapsed time drained the bucket: " + flawed.tokens());
        wall[0] += 1_800_000;
        assertFalse(flawed.tryAcquire(), "still locked out half an hour of real time later");
        assertTrue(flawed.tokens() < -1_000_000);
    }

    @RepeatedTest(50)
    @Timeout(30)
    void exactlyCapacityRequestsAreAdmittedUnderContention() throws Exception {
        TokenBucketLimiter<String> limiter = new TokenBucketLimiter<>(100, 1, Long.MAX_VALUE, 2, new FakeTicker());
        int threads = 8;
        AtomicInteger admitted = new AtomicInteger();
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 50; i++) {
                        if (limiter.tryAcquire("hot").allowed()) {
                            admitted.incrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
            assertEquals(100, admitted.get(), "400 attempts, 100 tokens, no refill");
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void keyTableNeverExceedsItsBoundWhileManyKeysRace() throws Exception {
        int maxKeys = 3;
        TokenBucketLimiter<Integer> limiter = new TokenBucketLimiter<>(5, 1, Long.MAX_VALUE, maxKeys, new FakeTicker());
        int threads = 8;
        AtomicInteger rejected = new AtomicInteger();
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int offset = t;
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < 40; i++) {
                        try {
                            limiter.tryAcquire((i + offset) % 9);
                        } catch (TooManyKeysException expected) {
                            rejected.incrementAndGet();
                        }
                        assertTrue(limiter.trackedKeys() <= maxKeys);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
            assertTrue(limiter.trackedKeys() <= maxKeys);
            assertTrue(rejected.get() > 0, "nine keys cannot fit in three slots when none refills");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void aCallerHoldingAStaleTickNeitherCreatesTokensNorRewindsTheBucketClock() throws Exception {
        CountDownLatch readTheClock = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicBoolean armed = new AtomicBoolean();
        Ticker pausing = () -> {
            long reading = ticker.nanos();
            if (armed.compareAndSet(true, false)) {
                readTheClock.countDown();
                awaitLatch(resume);
            }
            return reading;
        };
        TokenBucketLimiter<String> limiter = new TokenBucketLimiter<>(2, 1, 10, 2, pausing);
        limiter.tryAcquire("k", 2);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            armed.set(true);
            Future<Decision> slow = pool.submit(() -> limiter.tryAcquire("k"));
            awaitLatch(readTheClock);

            ticker.advance(10);
            assertTrue(limiter.tryAcquire("k").allowed(), "a fresher caller takes the token earned at tick 10");
            resume.countDown();

            Decision stale = slow.get(10, TimeUnit.SECONDS);
            assertFalse(stale.allowed(), "the caller that read tick 0 sees an empty bucket, not a rewound one");
            assertEquals(0, stale.remaining());
            assertFalse(limiter.tryAcquire("k").allowed());
            ticker.advance(10);
            assertTrue(limiter.tryAcquire("k").allowed(), "the bucket clock still counts from tick 10");
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("latch not released in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
