package lld.cases.library;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import lld.cases.library.CheckoutResult.Loaned;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class LibraryConcurrencyTest {
    private static final Instant START = Instant.parse("2026-03-02T10:00:00Z");
    private static final LibraryPolicy POLICY =
            new LibraryPolicy(ZoneId.of("Europe/London"), 14, 1, 25, 500, Duration.ofHours(48));

    private static List<MemberId> members(int count) {
        return IntStream.range(0, count).mapToObj(i -> new MemberId("m" + i)).toList();
    }

    private static <T> List<T> runTogether(ExecutorService pool, List<Callable<T>> jobs)
            throws Exception {
        CyclicBarrier gate = new CyclicBarrier(jobs.size());
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> job : jobs) {
            futures.add(pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return job.call();
            }));
        }
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(20, TimeUnit.SECONDS));
        }
        return results;
    }

    @RepeatedTest(50)
    void manyMembersRacingForTheLastCopyProduceExactlyOneLoan() throws Exception {
        TitleId title = new TitleId("rare");
        List<MemberId> everyone = members(16);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            for (int round = 0; round < 100; round++) {
                Library library = new Library(
                        new MutableClock(START),
                        new LibraryPolicy(ZoneId.of("UTC"), 14, 5, 25, 500, Duration.ofHours(48)),
                        Map.of(title, 1),
                        Set.copyOf(everyone));
                List<Callable<CheckoutResult>> jobs = new ArrayList<>();
                for (MemberId member : everyone) {
                    jobs.add(() -> library.checkOut(member, title));
                }

                long winners = runTogether(pool, jobs).stream().filter(r -> r instanceof Loaned).count();

                assertEquals(1, winners, "round " + round);
                assertEquals(List.of(), library.violations());
                long slots = everyone.stream()
                        .mapToInt(m -> library.memberStatus(m).orElseThrow().activeLoans())
                        .sum();
                assertEquals(1, slots, "losers must not keep a loan slot, round " + round);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void oneMemberBorrowingDifferentTitlesAtOnceNeverExceedsTheLimit() throws Exception {
        MemberId ana = new MemberId("ana");
        TitleId first = new TitleId("a");
        TitleId second = new TitleId("b");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 300; round++) {
                Library library = new Library(new MutableClock(START), POLICY, Map.of(first, 1, second, 1), Set.of(ana));
                List<CheckoutResult> results = runTogether(
                        pool,
                        List.of(() -> library.checkOut(ana, first), () -> library.checkOut(ana, second)));

                long loaned = results.stream().filter(r -> r instanceof Loaned).count();
                assertEquals(1, loaned, "round " + round + ": " + results);
                assertEquals(1, library.memberStatus(ana).orElseThrow().activeLoans());
                assertEquals(List.of(), library.violations());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void mixedOperationsFromEightThreadsKeepEveryInvariant() throws Exception {
        long seed = 20261025L;
        List<TitleId> titles = List.of(new TitleId("t0"), new TitleId("t1"), new TitleId("t2"));
        List<MemberId> everyone = members(8);
        MutableClock clock = new MutableClock(START);
        LibraryPolicy policy = new LibraryPolicy(ZoneId.of("UTC"), 14, 2, 25, 500, Duration.ofHours(1));
        Library library =
                new Library(clock, policy, Map.of(titles.get(0), 2, titles.get(1), 2, titles.get(2), 1), Set.copyOf(everyone));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> jobs = new ArrayList<>();
            for (int worker = 0; worker < 8; worker++) {
                MemberId me = everyone.get(worker);
                Random random = new Random(seed + worker);
                jobs.add(() -> {
                    List<Loan> mine = new ArrayList<>();
                    for (int i = 0; i < 3_000; i++) {
                        TitleId title = titles.get(random.nextInt(titles.size()));
                        switch (random.nextInt(6)) {
                            case 0, 1 -> {
                                if (library.checkOut(me, title) instanceof Loaned loaned) {
                                    mine.add(loaned.loan());
                                }
                            }
                            case 2 -> {
                                if (!mine.isEmpty()) {
                                    Loan loan = mine.remove(random.nextInt(mine.size()));
                                    assertTrue(library.returnCopy(loan.copy()) instanceof ReturnResult.Returned);
                                }
                            }
                            case 3 -> library.placeHold(me, title);
                            case 4 -> library.cancelHold(me, title);
                            default -> {
                                long owed = library.memberStatus(me).orElseThrow().outstandingFineCents();
                                if (owed > 0) {
                                    library.payFine(me, owed);
                                }
                                clock.advance(Duration.ofMinutes(30));
                            }
                        }
                    }
                    return mine.size();
                });
            }

            int stillOut = runTogether(pool, jobs).stream().mapToInt(Integer::intValue).sum();

            assertEquals(List.of(), library.violations(), "seed " + seed);
            int onLoan = 0;
            for (TitleId title : titles) {
                TitleStatus status = library.titleStatus(title).orElseThrow();
                int expectedCopies = title.equals(titles.get(2)) ? 1 : 2;
                assertEquals(expectedCopies, status.available() + status.onLoan() + status.reserved());
                onLoan += status.onLoan();
            }
            assertEquals(stillOut, onLoan);
        } finally {
            pool.shutdownNow();
        }
    }
}
