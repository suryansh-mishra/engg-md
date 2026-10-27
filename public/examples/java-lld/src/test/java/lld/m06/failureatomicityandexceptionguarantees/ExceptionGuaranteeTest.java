package lld.m06.failureatomicityandexceptionguarantees;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.m06.failureatomicityandexceptionguarantees.CopyThenCommitBank.Transfer;
import org.junit.jupiter.api.Test;

class ExceptionGuaranteeTest {

    private static final Map<String, Long> OPENING = Map.of("alice", 100L, "bob", 50L);

    @Test
    void mutateInPlaceLosesMoneyWhenFailureLandsBetweenTheTwoSteps() {
        Bank bank = new MutateInPlaceBank(OPENING, Fault.failAt("after-debit"));
        assertThrows(Fault.InjectedFailure.class, () -> bank.transfer("alice", "bob", 30));
        assertEquals(70, bank.balance("alice"));
        assertEquals(50, bank.balance("bob"));
        assertEquals(120, bank.total(), "30 units vanished: no guarantee at all");
    }

    @Test
    void copyThenCommitLeavesPublishedStateUntouchedAtEveryFailurePoint() {
        for (String point : List.of("after-debit", "before-commit")) {
            Bank bank = new CopyThenCommitBank(OPENING, Fault.failAt(point));
            assertThrows(Fault.InjectedFailure.class, () -> bank.transfer("alice", "bob", 30), point);
            assertEquals(OPENING, bank.snapshot(), "strong guarantee at " + point);
        }
    }

    @Test
    void successfulTransferConservesTotal() {
        Bank bank = new CopyThenCommitBank(OPENING, Fault.NONE);
        bank.transfer("alice", "bob", 30);
        assertEquals(70, bank.balance("alice"));
        assertEquals(80, bank.balance("bob"));
        assertEquals(150, bank.total());
    }

    @Test
    void validationFailuresAreRejectedBeforeAnyMutation() {
        Bank bank = new CopyThenCommitBank(OPENING, Fault.NONE);
        assertThrows(IllegalStateException.class, () -> bank.transfer("alice", "bob", 101));
        assertThrows(IllegalArgumentException.class, () -> bank.transfer("alice", "alice", 1));
        assertThrows(IllegalArgumentException.class, () -> bank.transfer("alice", "carol", 1));
        assertThrows(IllegalArgumentException.class, () -> bank.transfer("alice", "bob", 0));
        assertThrows(NullPointerException.class, () -> bank.transfer(null, "bob", 1));
        assertEquals(OPENING, bank.snapshot());
    }

    @Test
    void overflowOnTheCreditSideIsCaughtBeforeTheDebit() {
        Bank bank = new CopyThenCommitBank(Map.of("a", 10L, "b", Long.MAX_VALUE), Fault.NONE);
        assertThrows(ArithmeticException.class, () -> bank.transfer("a", "b", 1));
        assertEquals(10, bank.balance("a"));
    }

    @Test
    void batchStoppingAtFirstFailureOffersOnlyTheBasicGuarantee() {
        CopyThenCommitBank bank = new CopyThenCommitBank(OPENING, Fault.NONE);
        List<Transfer> batch = List.of(
                new Transfer("alice", "bob", 40), new Transfer("alice", "bob", 40), new Transfer("alice", "bob", 40));
        assertThrows(IllegalStateException.class, () -> bank.transferInOrderStoppingAtFirstFailure(batch));
        assertEquals(150, bank.total(), "invariant holds");
        assertNotEquals(OPENING, bank.snapshot(), "but the first two transfers stayed applied");
        assertEquals(20, bank.balance("alice"));
    }

    @Test
    void batchAllOrNothingLeavesOriginalStateOnAnyFailure() {
        CopyThenCommitBank bank = new CopyThenCommitBank(OPENING, Fault.NONE);
        List<Transfer> tooMuch = List.of(
                new Transfer("alice", "bob", 40), new Transfer("alice", "bob", 40), new Transfer("alice", "bob", 40));
        assertThrows(IllegalStateException.class, () -> bank.transferAllOrNothing(tooMuch));
        assertEquals(OPENING, bank.snapshot());
        CopyThenCommitBank crashing = new CopyThenCommitBank(OPENING, Fault.failAt("before-batch-commit"));
        assertThrows(Fault.InjectedFailure.class,
                () -> crashing.transferAllOrNothing(List.of(new Transfer("alice", "bob", 1))));
        assertEquals(OPENING, crashing.snapshot());
    }

    @Test
    void individuallySynchronizedStepsLetAnObserverSeeMoneyInFlight() throws Exception {
        CountDownLatch midway = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        Fault pause = point -> {
            midway.countDown();
            try {
                if (!resume.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("observer never released the transfer");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
        };
        Bank bank = new PerAccountLockBank(OPENING, pause);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> transfer = pool.submit(() -> bank.transfer("alice", "bob", 30));
            assertTrue(midway.await(5, TimeUnit.SECONDS));
            assertEquals(120, bank.total(), "debit visible, credit not yet: 30 units are 'in the air'");
            resume.countDown();
            transfer.get(5, TimeUnit.SECONDS);
            assertEquals(150, bank.total(), "eventually consistent in-process, never atomic");
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void copyThenCommitNeverExposesTheMiddleToAnObserver() throws Exception {
        CountDownLatch midway = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        Fault pause = point -> {
            if (!point.equals("after-debit")) {
                return;
            }
            midway.countDown();
            try {
                resume.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        CopyThenCommitBank bank = new CopyThenCommitBank(OPENING, pause);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> transfer = pool.submit(() -> bank.transfer("alice", "bob", 30));
            assertTrue(midway.await(5, TimeUnit.SECONDS));
            Future<Long> reader = pool.submit(bank::total);
            resume.countDown();
            assertEquals(150, reader.get(5, TimeUnit.SECONDS), "reader waits for the commit and sees all of it");
            transfer.get(5, TimeUnit.SECONDS);
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }
}
