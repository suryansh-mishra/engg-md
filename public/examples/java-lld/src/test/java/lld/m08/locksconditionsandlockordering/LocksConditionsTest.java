package lld.m08.locksconditionsandlockordering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lld.m08.locksconditionsandlockordering.OrderedBank.Account;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class LocksConditionsTest {

    private static void shutdown(ExecutorService pool) throws InterruptedException {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @Test
    @Timeout(30)
    void producersAndConsumersMoveEveryItemExactlyOnceWithinCapacity() throws Exception {
        BoundedBuffer<Integer> buffer = new BoundedBuffer<>(4);
        int producers = 3;
        int consumers = 3;
        int perProducer = 1_000;
        Map<Integer, Integer> seen = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(producers + consumers);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int p = 0; p < producers; p++) {
                int base = p * perProducer;
                work.add(pool.submit(() -> {
                    for (int i = 0; i < perProducer; i++) {
                        buffer.put(base + i);
                    }
                    return null;
                }));
            }
            int perConsumer = producers * perProducer / consumers;
            for (int c = 0; c < consumers; c++) {
                work.add(pool.submit(() -> {
                    for (int i = 0; i < perConsumer; i++) {
                        seen.merge(buffer.take(), 1, Integer::sum);
                    }
                    return null;
                }));
            }
            for (Future<?> future : work) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            shutdown(pool);
        }
        assertEquals(producers * perProducer, seen.size());
        assertTrue(seen.values().stream().allMatch(n -> n == 1));
        assertEquals(0, buffer.size());
        assertTrue(buffer.highWaterMark() <= 4);
    }

    @Test
    @Timeout(10)
    void timedOfferOnAFullBufferReturnsFalseAndKeepsContents() throws Exception {
        BoundedBuffer<String> buffer = new BoundedBuffer<>(1);
        buffer.put("a");
        assertFalse(buffer.offer("b", 20, TimeUnit.MILLISECONDS));
        assertEquals(1, buffer.size());
        assertEquals("a", buffer.take());
        assertNull(buffer.poll(20, TimeUnit.MILLISECONDS));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void blockedTakeIsInterruptibleAndLeavesTheBufferUsable() throws Exception {
        BoundedBuffer<String> buffer = new BoundedBuffer<>(2);
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread taker = new Thread(() -> {
            started.countDown();
            try {
                buffer.take();
            } catch (InterruptedException e) {
                failure.set(e);
            }
        }, "buffer-taker");
        taker.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        taker.interrupt();
        taker.join(5_000);
        assertFalse(taker.isAlive());
        assertTrue(failure.get() instanceof InterruptedException);
        buffer.put("still works");
        assertEquals("still works", buffer.take());
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BoundedBuffer<String>(0));
        BoundedBuffer<String> buffer = new BoundedBuffer<>(1);
        assertThrows(NullPointerException.class, () -> buffer.put(null));
    }

    @Test
    @Timeout(30)
    void opposingTransfersFinishAndConserveTheTotal() throws Exception {
        Account a = new Account(1, 1_000);
        Account b = new Account(2, 1_000);
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> work = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                boolean forward = t % 2 == 0;
                long seed = 100 + t;
                work.add(pool.submit(() -> {
                    Random random = new Random(seed);
                    for (int i = 0; i < 5_000; i++) {
                        long amount = 1 + random.nextInt(50);
                        if (forward) {
                            OrderedBank.transfer(a, b, amount);
                        } else {
                            OrderedBank.transfer(b, a, amount);
                        }
                    }
                }));
            }
            for (Future<?> future : work) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            shutdown(pool);
        }
        assertEquals(2_000, a.balance() + b.balance());
        assertTrue(a.balance() >= 0 && b.balance() >= 0);
    }

    @Test
    void transferRejectsInsufficientFundsAndSameAccount() {
        Account a = new Account(1, 10);
        Account b = new Account(2, 0);
        assertFalse(OrderedBank.transfer(a, b, 11));
        assertTrue(OrderedBank.transfer(a, b, 10));
        assertEquals(0, a.balance());
        assertThrows(IllegalArgumentException.class, () -> OrderedBank.transfer(a, a, 1));
    }

    @Test
    void holdingTheReadLockCannotAcquireTheWriteLockButWriterCanDowngrade() {
        ReadMostlyStore store = new ReadMostlyStore();
        store.put("k", "v1");
        var rw = store.lockForTest();
        rw.readLock().lock();
        try {
            assertFalse(rw.writeLock().tryLock());
        } finally {
            rw.readLock().unlock();
        }
        assertEquals("v2", store.putAndReadBack("k", "v2"));
        assertEquals(0, rw.getReadHoldCount());
        assertFalse(rw.isWriteLocked());
        assertEquals("v2", store.get("k").orElseThrow());
    }
}
