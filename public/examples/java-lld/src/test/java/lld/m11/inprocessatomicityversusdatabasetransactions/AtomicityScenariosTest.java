package lld.m11.inprocessatomicityversusdatabasetransactions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Six scenarios, one test each; the lesson's table names who guarantees what in each. */
class AtomicityScenariosTest {

    private static final Map<String, Long> OPENING = Map.of("alice", 100L, "bob", 50L);

    private static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Failure(String message) {
            super(message);
        }
    }

    private static Hook failAt(String target) {
        return point -> {
            if (point.equals(target)) {
                throw new Failure(point);
            }
        };
    }

    @Test
    void scenario1_oneLockMakesCompoundUpdatesFromManyThreadsExact() throws Exception {
        LockedAccounts accounts = new LockedAccounts(OPENING, Hook.NONE);
        int threads = 8;
        int perThread = 2_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        accounts.deposit("alice", 1);
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(100 + threads * perThread, accounts.balance("alice"), "the lock guarantees no lost update");
    }

    @Test
    void scenario2_aLockDoesNotRollBackAnUpdateThatThrowsHalfway() {
        LockedAccounts accounts = new LockedAccounts(OPENING, failAt("after-debit"));
        assertThrows(Failure.class, () -> accounts.transfer("alice", "bob", 30));
        assertEquals(70, accounts.balance("alice"), "the lock was released by finally; the debit stayed");
        assertEquals(120, accounts.total(), "30 units are gone: in-process atomicity is not failure atomicity");
    }

    @Test
    void scenario3_aLockedInMemoryStateDiesWithTheProcessWhileCommittedStateSurvives() {
        LockedAccounts process1 = new LockedAccounts(OPENING, Hook.NONE);
        process1.transfer("alice", "bob", 30);
        LockedAccounts process2 = new LockedAccounts(OPENING, Hook.NONE);
        assertEquals(100, process2.balance("alice"), "restart: the transfer left no trace anywhere");

        SimulatedDatabase db = new SimulatedDatabase(OPENING, Hook.NONE);
        SimulatedDatabase.Tx crashed = db.begin();
        crashed.write("alice", 70);
        crashed.write("bob", 80);
        crashed = null; // the client process "crashes" before commit
        assertEquals(OPENING, db.snapshot(), "uncommitted writes were never visible and are simply gone");

        SimulatedDatabase.Tx committed = db.begin();
        committed.write("alice", 70);
        committed.write("bob", 80);
        committed.commit();
        committed = null; // the client now crashes; the commit was acknowledged first
        assertEquals(Map.of("alice", 70L, "bob", 80L), db.snapshot(), "committed state outlives every client");
    }

    @Test
    void scenario4_twoIndependentlyLockedSystemsExposeTheMiddleOfACrossSystemTransfer() throws Exception {
        CountDownLatch midway = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        LockedAccounts bankA = new LockedAccounts(Map.of("alice", 100L), Hook.NONE);
        LockedAccounts bankB = new LockedAccounts(Map.of("bob", 50L), Hook.NONE);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> transfer = pool.submit(() -> {
                bankA.deposit("alice", -30);
                midway.countDown();
                try {
                    resume.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                bankB.deposit("bob", 30);
            });
            assertTrue(midway.await(5, TimeUnit.SECONDS));
            assertEquals(120, bankA.total() + bankB.total(), "each lock is fine; the pair is not atomic");
            resume.countDown();
            transfer.get(5, TimeUnit.SECONDS);
            assertEquals(150, bankA.total() + bankB.total());
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void scenario5_aSecondSystemFailingAfterCommitDoesNotUndoTheCommit() {
        SimulatedDatabase db = new SimulatedDatabase(OPENING, Hook.NONE);
        AtomicInteger notifications = new AtomicInteger();
        Runnable unreachableNotifier = () -> {
            notifications.incrementAndGet();
            throw new Failure("notification service unavailable");
        };
        SimulatedDatabase.Tx tx = db.begin();
        tx.write("alice", 70);
        tx.write("bob", 80);
        tx.commit();
        assertThrows(Failure.class, unreachableNotifier::run);
        assertEquals(Map.of("alice", 70L, "bob", 80L), db.snapshot(), "the database commit stands");
        assertEquals(1, notifications.get(), "the notification was attempted once and its outcome is the caller's problem");
    }

    @Test
    void scenario6_readersSeeAllOrNothingOfACommittedTransactionButHalfOfPerKeyUpdates() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        Hook pause = point -> {
            inside.countDown();
            try {
                resume.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        SimulatedDatabase db = new SimulatedDatabase(OPENING, pause);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = pool.submit(() -> {
                SimulatedDatabase.Tx tx = db.begin();
                tx.write("alice", 70);
                tx.write("bob", 80);
                tx.commit();
            });
            assertTrue(inside.await(5, TimeUnit.SECONDS));
            Future<Map<String, Long>> reader = pool.submit(db::snapshot);
            resume.countDown();
            Map<String, Long> seen = reader.get(5, TimeUnit.SECONDS);
            writer.get(5, TimeUnit.SECONDS);
            assertEquals(Map.of("alice", 70L, "bob", 80L), seen, "the reader waited and saw the complete commit");
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }

        Map<String, Long> perKey = new ConcurrentHashMap<>(OPENING);
        CountDownLatch halfDone = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        ExecutorService pool2 = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = pool2.submit(() -> {
                perKey.put("alice", 70L);
                halfDone.countDown();
                try {
                    finish.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                perKey.put("bob", 80L);
            });
            assertTrue(halfDone.await(5, TimeUnit.SECONDS));
            assertEquals(Map.of("alice", 70L, "bob", 50L), new HashMap<>(perKey),
                    "each put is atomic on its own; nothing makes the pair atomic, so a reader sees half");
            finish.countDown();
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            finish.countDown();
            pool2.shutdownNow();
        }
    }
}
