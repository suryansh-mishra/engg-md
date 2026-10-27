package lld.m05.dependencyinversionandseams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.m05.dependencyinversionandseams.demo.BrokenLazySingleton;
import lld.m05.dependencyinversionandseams.demo.DclSingleton;
import lld.m05.dependencyinversionandseams.demo.EagerSingleton;
import lld.m05.dependencyinversionandseams.demo.EnumSingleton;
import lld.m05.dependencyinversionandseams.demo.HolderSingleton;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class SingletonTest {

    @RepeatedTest(50)
    void brokenLazyInitializationCreatesTwoInstancesUnderAForcedInterleaving() throws Exception {
        BrokenLazySingleton.resetForTests();
        CountDownLatch firstHasChecked = new CountDownLatch(1);
        CountDownLatch secondHasFinished = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<BrokenLazySingleton> first = pool.submit(() -> BrokenLazySingleton.getInstance(() -> {
                firstHasChecked.countDown();
                try {
                    if (!secondHasFinished.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("second caller never finished");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }));
            if (!firstHasChecked.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("first caller never reached the gap");
            }
            BrokenLazySingleton second = BrokenLazySingleton.getInstance(() -> { });
            secondHasFinished.countDown();

            assertNotSame(second, first.get(10, TimeUnit.SECONDS));
            assertEquals(2, BrokenLazySingleton.created());
        } finally {
            pool.shutdownNow();
            BrokenLazySingleton.resetForTests();
        }
    }

    @RepeatedTest(50)
    void doubleCheckedLockingWithVolatileYieldsOneInstanceUnderContention() throws Exception {
        for (int round = 0; round < 20; round++) {
            DclSingleton.resetForTests();
            List<DclSingleton> seen = callTogether(8, DclSingleton::getInstance);

            for (DclSingleton each : seen) {
                assertSame(seen.get(0), each, "round " + round);
            }
            assertEquals(1, DclSingleton.created(), "round " + round);
        }
        DclSingleton.resetForTests();
    }

    @RepeatedTest(50)
    void holderIdiomYieldsOneInstanceUnderContention() throws Exception {
        List<HolderSingleton> seen = callTogether(8, HolderSingleton::getInstance);

        for (HolderSingleton each : seen) {
            assertSame(HolderSingleton.getInstance(), each);
        }
    }

    @Test
    void enumHasExactlyItsDeclaredConstant() {
        assertSame(EnumSingleton.INSTANCE, EnumSingleton.valueOf("INSTANCE"));
        assertEquals(1, EnumSingleton.values().length);
    }

    @Test
    void mutableGlobalStateLeaksFromOneTestIntoTheNext() {
        EagerSingleton settings = EagerSingleton.getInstance();
        try {
            settings.setRegion("US");

            // a later, unrelated test that assumes the default
            assertEquals("US", EagerSingleton.getInstance().region());
            assertEquals("EU", EagerSingleton.DEFAULT_REGION);
        } finally {
            settings.setRegion(EagerSingleton.DEFAULT_REGION);
        }
    }

    private static <T> List<T> callTogether(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
