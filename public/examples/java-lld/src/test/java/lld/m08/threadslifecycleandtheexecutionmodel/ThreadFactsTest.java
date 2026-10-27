package lld.m08.threadslifecycleandtheexecutionmodel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class ThreadFactsTest {

    @Test
    void newThreadIsNewAndFinishedThreadIsTerminated() throws InterruptedException {
        assertEquals(Thread.State.NEW, ThreadFacts.stateBeforeStart());
        assertEquals(Thread.State.TERMINATED, ThreadFacts.stateAfterJoin());
    }

    @Test
    void threadCannotBeRestarted() throws InterruptedException {
        assertTrue(ThreadFacts.secondStartIsRejected());
    }

    @Test
    void uncaughtExceptionStaysOnTheFailingThread() throws InterruptedException {
        Throwable escaped = ThreadFacts.uncaughtFailureOf(() -> {
            throw new IllegalStateException("boom");
        });
        assertInstanceOf(IllegalStateException.class, escaped);
        assertEquals("boom", escaped.getMessage());
    }

    @Test
    void joinOrdersWritesBeforeTheReturnOfJoin() throws InterruptedException {
        assertEquals(42, ThreadFacts.valueWrittenByThreadReadAfterJoin());
    }

    @Test
    void threadsStartNonDaemonUnlessAskedOtherwise() {
        assertTrue(ThreadFacts.threadCreatedByNonDaemonCallerIsNonDaemon());
    }

    @RepeatedTest(50)
    @Timeout(10)
    void forcedInterleavingLosesOneOfTwoIncrements() throws InterruptedException {
        assertEquals(1, ThreadFacts.twoIncrementsWithForcedInterleaving());
    }
}
