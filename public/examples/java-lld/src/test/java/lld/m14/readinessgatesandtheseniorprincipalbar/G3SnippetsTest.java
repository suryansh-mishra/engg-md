package lld.m14.readinessgatesandtheseniorprincipalbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.m14.readinessgatesandtheseniorprincipalbar.G3Snippets.Account;
import lld.m14.readinessgatesandtheseniorprincipalbar.G3Snippets.Gap;
import org.junit.jupiter.api.Test;

class G3SnippetsTest {

    private static <T> List<T> runBoth(Callable<T> a, Callable<T> b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<T> fa = pool.submit(a);
            Future<T> fb = pool.submit(b);
            return List.of(fa.get(10, TimeUnit.SECONDS), fb.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void s1_brokenClaimLetsBothCallersWinAndTheSynchronizedClaimLetsOne() throws Exception {
        G3Snippets.BrokenClaim broken = new G3Snippets.BrokenClaim(Gap.rendezvous(2_000));
        assertEquals(List.of(true, true), runBoth(broken::claim, broken::claim));

        G3Snippets.FixedClaim fixed = new G3Snippets.FixedClaim(Gap.rendezvous(150));
        List<Boolean> results = runBoth(fixed::claim, fixed::claim);
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
    }

    @Test
    void s2_brokenCounterLosesAnUpdateAndTheSynchronizedCounterDoesNot() throws Exception {
        G3Snippets.BrokenCounter broken = new G3Snippets.BrokenCounter(Gap.rendezvous(2_000));
        runBoth(() -> { broken.increment(); return 0; }, () -> { broken.increment(); return 0; });
        assertEquals(1, broken.value()); // two increments, one result

        G3Snippets.FixedCounter fixed = new G3Snippets.FixedCounter(Gap.rendezvous(150));
        runBoth(() -> { fixed.increment(); return 0; }, () -> { fixed.increment(); return 0; });
        assertEquals(2, fixed.value());
    }

    @Test
    void s5_oppositeTransfersFormALockCycleUnlessLocksAreTakenInIdOrder() throws Exception {
        Account a = new Account(1, 100);
        Account b = new Account(2, 100);
        Gap gap = Gap.rendezvous(2_000);
        List<Boolean> broken = runBoth(
                () -> G3Snippets.brokenTransfer(a, b, 10, gap, 300),
                () -> G3Snippets.brokenTransfer(b, a, 20, gap, 300));
        assertEquals(List.of(false, false), broken); // each held one lock and timed out on the other
        assertEquals(100, a.balance());
        assertEquals(100, b.balance());

        Account c = new Account(1, 100);
        Account d = new Account(2, 100);
        Gap ordered = Gap.rendezvous(150);
        List<Boolean> fixed = runBoth(
                () -> G3Snippets.orderedTransfer(c, d, 10, ordered, 5_000),
                () -> G3Snippets.orderedTransfer(d, c, 20, ordered, 5_000));
        assertEquals(List.of(true, true), fixed);
        assertEquals(110, c.balance());
        assertEquals(90, d.balance());
    }

    @Test
    void s6_getThenPutOnAConcurrentMapLosesACountButMergeDoesNot() throws Exception {
        G3Snippets.BrokenWordCount broken = new G3Snippets.BrokenWordCount(Gap.rendezvous(2_000));
        runBoth(() -> { broken.add("x"); return 0; }, () -> { broken.add("x"); return 0; });
        assertEquals(1, broken.count("x"));

        G3Snippets.FixedWordCount fixed = new G3Snippets.FixedWordCount();
        runBoth(() -> { for (int i = 0; i < 5_000; i++) fixed.add("x"); return 0; },
                () -> { for (int i = 0; i < 5_000; i++) fixed.add("x"); return 0; });
        assertEquals(10_000, fixed.count("x"));
    }

    @Test
    void s4_aVolatileStopFlagEndsTheWorkerLoop() throws Exception {
        G3Snippets.StoppableWorker worker = new G3Snippets.StoppableWorker();

        assertTrue(G3Snippets.runUntilStopped(worker, 5_000));
        assertTrue(worker.iterations() > 0);
    }
}
