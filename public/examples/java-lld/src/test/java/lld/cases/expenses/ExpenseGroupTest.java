package lld.cases.expenses;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ExpenseGroupTest {
    private static long sum(Map<String, Long> map) {
        return map.values().stream().mapToLong(Long::longValue).sum();
    }

    @ParameterizedTest
    @CsvSource({
            "100, 3, 34;33;33",
            "101, 3, 34;34;33",
            "1, 3, 1;0;0",
            "2, 5, 1;1;0;0;0",
            "10, 4, 3;3;2;2"})
    void equalSplitGivesTheRemainderToTheLowestIds(long total, int count, String expected) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add("m" + i);
        }
        Map<String, Long> shares = new SplitStrategy.Equal(ids).allocate(total);

        List<Long> actual = new ArrayList<>(shares.values());
        List<Long> wanted = new ArrayList<>();
        for (String part : expected.split(";")) {
            wanted.add(Long.parseLong(part));
        }
        assertEquals(wanted, actual);
        assertEquals(total, sum(shares));
    }

    @Test
    void equalSplitIsIndependentOfParticipantOrder() {
        Map<String, Long> forward = new SplitStrategy.Equal(List.of("a", "b", "c")).allocate(100);
        Map<String, Long> backward = new SplitStrategy.Equal(List.of("c", "b", "a")).allocate(100);
        assertEquals(forward, backward);
    }

    @Test
    void percentSplitUsesLargestRemainderAndConserves() {
        Map<String, Integer> basis = new TreeMap<>(Map.of("a", 3333, "b", 3333, "c", 3334));
        Map<String, Long> shares = new SplitStrategy.Percent(basis).allocate(100);

        assertEquals(100, sum(shares));
        assertEquals(Map.of("a", 33L, "b", 33L, "c", 34L), shares);

        Map<String, Long> tiny = new SplitStrategy.Percent(Map.of("a", 5000, "b", 5000)).allocate(1);
        assertEquals(1, sum(tiny));
        assertEquals(1L, tiny.get("a"), "tie goes to the lowest id");
    }

    @Test
    void invalidSplitsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SplitStrategy.Percent(Map.of("a", 5000, "b", 4999)));
        assertThrows(IllegalArgumentException.class, () -> new SplitStrategy.Percent(Map.of("a", 10001, "b", -1)));
        assertThrows(IllegalArgumentException.class, () -> new SplitStrategy.Equal(List.of("a", "a")));
        assertThrows(IllegalArgumentException.class, () -> new SplitStrategy.Equal(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SplitStrategy.Exact(Map.of("a", 60L, "b", 30L)).allocate(100));
        assertThrows(IllegalArgumentException.class, () -> new SplitStrategy.Exact(Map.of("a", 110L, "b", -10L)).allocate(100));
        assertThrows(IllegalArgumentException.class, () -> new SplitStrategy.Equal(List.of("a")).allocate(0));
        assertThrows(ArithmeticException.class,
                () -> new SplitStrategy.Percent(Map.of("a", 5000, "b", 5000)).allocate(Long.MAX_VALUE / 2));
    }

    @Test
    void groupRejectsUnknownMembersAndLeavesNoPartialState() {
        ExpenseGroup group = new ExpenseGroup(Set.of("a", "b"));

        assertThrows(IllegalArgumentException.class,
                () -> group.addExpense("zed", 100, new SplitStrategy.Equal(List.of("a", "b")), "x"));
        assertThrows(IllegalArgumentException.class,
                () -> group.addExpense("a", 100, new SplitStrategy.Equal(List.of("a", "zed")), "x"));
        assertThrows(IllegalArgumentException.class, () -> group.settle("a", "a", 5));
        assertThrows(IllegalArgumentException.class, () -> group.settle("a", "b", 0));

        assertTrue(group.expenses().isEmpty());
        assertTrue(group.settlements().isEmpty());
        assertEquals(Map.of("a", 0L, "b", 0L), group.balances());
    }

    @Test
    void balancesAndSettlementsWorkedExample() {
        ExpenseGroup group = new ExpenseGroup(Set.of("a", "b", "c"));
        group.addExpense("a", 90, new SplitStrategy.Equal(List.of("a", "b", "c")), "dinner");
        group.addExpense("b", 30, new SplitStrategy.Exact(Map.of("a", 10L, "c", 20L)), "taxi");

        assertEquals(Map.of("a", 50L, "b", 0L, "c", -50L), group.balances());
        List<Transfer> plan = group.suggestSettlements();
        assertEquals(List.of(new Transfer("c", "a", 50)), plan);

        group.settle("c", "a", 50);
        assertEquals(Map.of("a", 0L, "b", 0L, "c", 0L), group.balances());
        assertTrue(group.suggestSettlements().isEmpty());
    }

    @Test
    void seededRandomWorkloadConservesAndSettlementPlanZeroesEveryBalance() {
        long seed = 20240607L;
        SplittableRandom random = new SplittableRandom(seed);
        List<String> ids = List.of("a", "b", "c", "d", "e", "f", "g");
        ExpenseGroup group = new ExpenseGroup(Set.copyOf(ids));
        for (int step = 0; step < 400; step++) {
            String context = "seed=" + seed + " step=" + step;
            String payer = ids.get(random.nextInt(ids.size()));
            long total = 1 + random.nextLong(100_000);
            List<String> participants = new ArrayList<>(ids);
            java.util.Collections.shuffle(participants, new java.util.Random(random.nextLong()));
            participants = participants.subList(0, 1 + random.nextInt(ids.size()));
            Expense expense;
            if (random.nextBoolean()) {
                expense = group.addExpense(payer, total, new SplitStrategy.Equal(participants), "e");
            } else {
                Map<String, Integer> basis = new TreeMap<>();
                int left = SplitStrategy.Percent.WHOLE;
                for (int i = 0; i < participants.size(); i++) {
                    int part = i == participants.size() - 1 ? left : random.nextInt(left + 1);
                    basis.put(participants.get(i), part);
                    left -= part;
                }
                expense = group.addExpense(payer, total, new SplitStrategy.Percent(basis), "e");
            }
            assertEquals(total, sum(expense.shares()), context);
            assertEquals(0, sum(group.balances()), context);
        }
        for (Transfer transfer : group.suggestSettlements()) {
            group.settle(transfer.from(), transfer.to(), transfer.amount());
        }
        group.balances().forEach((member, net) -> assertEquals(0L, net, "seed=" + seed + " member=" + member));
        assertTrue(group.suggestSettlements().isEmpty());
    }

    @Test
    void settlementPlanHasAtMostMembersMinusOneTransfers() {
        long seed = 7;
        SplittableRandom random = new SplittableRandom(seed);
        for (int round = 0; round < 200; round++) {
            int n = 2 + random.nextInt(8);
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                ids.add("m" + i);
            }
            ExpenseGroup group = new ExpenseGroup(Set.copyOf(ids));
            for (int i = 0; i < 20; i++) {
                group.addExpense(ids.get(random.nextInt(n)), 1 + random.nextLong(5000),
                        new SplitStrategy.Equal(ids), "e");
            }
            assertTrue(group.suggestSettlements().size() <= n - 1, "seed=" + seed + " round=" + round);
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void concurrentExpensesNeverLoseUpdatesOrBreakConservation() throws Exception {
        ExpenseGroup group = new ExpenseGroup(Set.of("a", "b", "c"));
        int threads = 6;
        int perThread = 20;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    for (int i = 0; i < perThread; i++) {
                        group.addExpense("a", 100, new SplitStrategy.Equal(List.of("a", "b", "c")), "e");
                        assertEquals(0, sum(group.balances()));
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
            assertEquals(threads * perThread, group.expenses().size());
            long ids = group.expenses().stream().map(Expense::id).distinct().count();
            assertEquals(threads * perThread, ids);
            // each 100 splits 34/33/33 with the extra unit on the lowest id, so a nets 66 per expense
            int count = threads * perThread;
            assertEquals(Map.of("a", 66L * count, "b", -33L * count, "c", -33L * count), group.balances());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void readerCannotObserveAnExpenseUntilTheWriterLeavesTheCriticalSection() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch letWriterFinish = new CountDownLatch(1);
        ExpenseGroup group = new ExpenseGroup(Set.of("a", "b", "c"), () -> {
            inside.countDown();
            awaitLatch(letWriterFinish);
        });
        Thread[] reader = new Thread[1];
        ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
            Thread t = new Thread(runnable);
            t.setDaemon(true);
            return t;
        });
        try {
            Future<Expense> writer = pool.submit(
                    () -> group.addExpense("a", 100, new SplitStrategy.Equal(List.of("a", "b", "c")), "dinner"));
            awaitLatch(inside);
            Future<Map<String, Long>> observed = pool.submit(() -> {
                reader[0] = Thread.currentThread();
                return group.balances();
            });
            long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((reader[0] == null || reader[0].getState() != Thread.State.WAITING) && System.nanoTime() < giveUp) {
                Thread.onSpinWait();
            }
            assertEquals(Thread.State.WAITING, reader[0].getState(), "the reader is parked on the group lock");
            letWriterFinish.countDown();

            writer.get(5, TimeUnit.SECONDS);
            Map<String, Long> balances = observed.get(5, TimeUnit.SECONDS);
            assertEquals(Map.of("a", 66L, "b", -33L, "c", -33L), balances, "the reader saw the whole expense");
            assertEquals(0, sum(balances));
        } finally {
            letWriterFinish.countDown();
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
