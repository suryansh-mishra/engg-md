package lld.m08.synchronizedmonitorsandvisibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lld.m08.synchronizedmonitorsandvisibility.Ledger.Snapshot;
import lld.m08.synchronizedmonitorsandvisibility.demo.WrongLockLedger;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class MonitorTest {

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static void shutdown(ExecutorService pool) throws InterruptedException {
        pool.shutdownNow();
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void readerUnderADifferentLockSeesTheTransferHalfDone() throws Exception {
        CountDownLatch midUpdate = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        WrongLockLedger ledger = new WrongLockLedger(50, 50, () -> {
            midUpdate.countDown();
            await(resume);
        });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = pool.submit(() -> ledger.move(10));
            await(midUpdate);
            Snapshot seen = ledger.snapshot();
            resume.countDown();
            writer.get(5, TimeUnit.SECONDS);
            assertEquals(new Snapshot(40, 50), seen);
            assertNotEquals(100, seen.sum());
            assertEquals(100, ledger.snapshot().sum());
        } finally {
            resume.countDown();
            shutdown(pool);
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void readerUnderTheSameLockNeverSeesTheTransferHalfDone() throws Exception {
        CountDownLatch midUpdate = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        CountDownLatch readerStarted = new CountDownLatch(1);
        Ledger ledger = new Ledger(50, 50, () -> {
            midUpdate.countDown();
            await(resume);
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = pool.submit(() -> ledger.move(10));
            await(midUpdate);
            Future<Snapshot> reader = pool.submit(() -> {
                readerStarted.countDown();
                return ledger.snapshot();
            });
            await(readerStarted);
            resume.countDown();
            writer.get(5, TimeUnit.SECONDS);
            Snapshot seen = reader.get(5, TimeUnit.SECONDS);
            assertEquals(100, seen.sum());
            assertEquals(new Snapshot(40, 60), seen);
        } finally {
            resume.countDown();
            shutdown(pool);
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void mailboxHandsOverPlainDataWrittenBeforePut() throws Exception {
        SingleSlotMailbox<int[]> mailbox = new SingleSlotMailbox<>();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<int[]> consumer = pool.submit(mailbox::take);
            int[] payload = new int[3];
            payload[0] = 7;
            payload[1] = 8;
            payload[2] = 9;
            mailbox.put(payload);
            assertEquals(9, consumer.get(5, TimeUnit.SECONDS)[2]);
        } finally {
            shutdown(pool);
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void blockedTakeEndsWithInterruptedExceptionWhenInterrupted() throws Exception {
        SingleSlotMailbox<String> mailbox = new SingleSlotMailbox<>();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<String> outcome = new AtomicReference<>();
        Thread consumer = new Thread(() -> {
            started.countDown();
            try {
                outcome.set(mailbox.take());
            } catch (InterruptedException e) {
                outcome.set("interrupted");
            }
        }, "mailbox-consumer");
        consumer.start();
        await(started);
        consumer.interrupt();
        consumer.join(5_000);
        assertTrue(!consumer.isAlive());
        assertEquals("interrupted", outcome.get());
    }
}
