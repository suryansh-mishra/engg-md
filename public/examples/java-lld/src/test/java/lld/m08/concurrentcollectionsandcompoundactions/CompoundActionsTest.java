package lld.m08.concurrentcollectionsandcompoundactions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.m08.concurrentcollectionsandcompoundactions.CompoundActions.Registry;
import lld.m08.concurrentcollectionsandcompoundactions.CompoundActions.WordCounts;
import lld.m08.concurrentcollectionsandcompoundactions.demo.CheckThenActMaps;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class CompoundActionsTest {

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

    private static <T> List<T> runAll(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(task));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @RepeatedTest(50)
    @Timeout(20)
    void getThenPutLosesAnIncrementOnAConcurrentMap() throws Exception {
        CyclicBarrier bothRead = new CyclicBarrier(2);
        CheckThenActMaps maps = new CheckThenActMaps(() -> rendezvous(bothRead));
        runAll(List.of(() -> {
            maps.increment("k");
            return null;
        }, () -> {
            maps.increment("k");
            return null;
        }));
        assertEquals(1, maps.count("k"));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void checkThenPutCreatesTwoObjectsForOneKey() throws Exception {
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        AtomicInteger created = new AtomicInteger();
        CheckThenActMaps maps = new CheckThenActMaps(() -> rendezvous(bothChecked));
        List<Object> results = runAll(List.of(
                () -> maps.getOrCreate("k", k -> {
                    created.incrementAndGet();
                    return new Object();
                }),
                () -> maps.getOrCreate("k", k -> {
                    created.incrementAndGet();
                    return new Object();
                })));
        assertEquals(2, created.get());
        assertNotSame(results.get(0), results.get(1));
    }

    @RepeatedTest(50)
    @Timeout(20)
    void computeIfAbsentRunsTheFactoryOnceAndSharesTheResult() throws Exception {
        AtomicInteger created = new AtomicInteger();
        Registry<String, Object> registry = new Registry<>(k -> {
            created.incrementAndGet();
            return new Object();
        });
        CyclicBarrier start = new CyclicBarrier(2);
        List<Object> results = runAll(List.of(() -> {
            rendezvous(start);
            return registry.getOrCreate("k");
        }, () -> {
            rendezvous(start);
            return registry.getOrCreate("k");
        }));
        assertEquals(1, created.get());
        assertSame(results.get(0), results.get(1));
    }

    @Test
    @Timeout(30)
    void mergeCountsEveryIncrementFromManyThreads() throws Exception {
        WordCounts counts = new WordCounts();
        int threads = 4;
        int perThread = 10_000;
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            tasks.add(() -> {
                for (int i = 0; i < perThread; i++) {
                    counts.count(i % 2 == 0 ? "even" : "odd");
                }
                return null;
            });
        }
        runAll(tasks);
        assertEquals(threads * perThread / 2, counts.get("even"));
        assertEquals(threads * perThread / 2, counts.get("odd"));
        assertEquals(threads * perThread, counts.totalWhenQuiescent());
    }

    @Test
    void concurrentMapIteratorToleratesChangesButArrayListIteratorFailsFast() {
        Map<Integer, String> map = new ConcurrentHashMap<>(Map.of(1, "a", 2, "b", 3, "c"));
        int visited = 0;
        for (Integer key : map.keySet()) {
            if (key < 100) {
                map.put(key + 100, "added during iteration");
            }
            visited++;
        }
        assertTrue(visited >= 3, "weakly consistent: sees at least what existed at creation");
        List<Integer> plain = new ArrayList<>(List.of(1, 2, 3));
        assertThrows(ConcurrentModificationException.class, () -> {
            for (Integer value : plain) {
                plain.add(value + 10);
            }
        });
    }

    @Test
    void copyOnWriteIteratorIsASnapshotOfTheMomentItWasCreated() {
        CopyOnWriteArrayList<String> list = new CopyOnWriteArrayList<>(List.of("a", "b"));
        List<String> seen = new ArrayList<>();
        for (String s : list) {
            seen.add(s);
            list.add(s + "!");
        }
        assertEquals(List.of("a", "b"), seen);
        assertEquals(4, list.size());
    }

    @Test
    void concurrentMapRejectsNullKeysAndValues() {
        Map<String, String> map = new ConcurrentHashMap<>();
        assertThrows(NullPointerException.class, () -> map.put(null, "v"));
        assertThrows(NullPointerException.class, () -> map.put("k", null));
    }
}
