package lld.m05.dependencyinversionandseams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.m05.dependencyinversionandseams.adapter.InMemoryLoanRepository;
import lld.m05.dependencyinversionandseams.app.LibraryApp;
import lld.m05.dependencyinversionandseams.demo.StaticLoanService;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class SeamsTest {

    private static final Instant START = Instant.parse("2025-03-01T09:00:00Z");

    /** A fake clock: the seam that lets a test move time without sleeping. */
    private static final class SettableClock extends Clock {
        private volatile Instant now;

        SettableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final SettableClock clock = new SettableClock(START);
    private final LoanService service = LibraryApp.wire(clock);

    @Test
    void dueDateIsFourteenDaysFromTheInjectedClock() {
        assertEquals(START.plus(Duration.ofDays(14)), service.checkOut("b1", "asha").dueAt());
    }

    @Test
    void feeIsChargedPerFullOverdueDayAndNotBefore() {
        service.checkOut("b1", "asha");
        clock.advance(Duration.ofDays(14));
        assertEquals(0, service.giveBack("b1"), "exactly at the due instant");

        service.checkOut("b2", "ben");
        clock.advance(Duration.ofDays(14).plusHours(5));
        assertEquals(0, service.giveBack("b2"), "five hours late is not a full day");

        service.checkOut("b3", "chi");
        clock.advance(Duration.ofDays(17).plusHours(2));
        assertEquals(75, service.giveBack("b3"), "three full days at 25 cents");
    }

    @Test
    void secondCheckOutOfTheSameBookAndUnknownReturnAreRejected() {
        service.checkOut("b1", "asha");

        assertThrows(IllegalStateException.class, () -> service.checkOut("b1", "ben"));
        assertThrows(IllegalStateException.class, () -> service.giveBack("nope"));
    }

    @Test
    void compositionRootRunsReproduciblyWithAFixedClock() {
        Clock fixed = Clock.fixed(START, ZoneOffset.UTC);

        assertEquals("due 2025-03-15T09:00:00Z\nfee 0\n", LibraryApp.run(fixed));
        assertEquals(LibraryApp.run(fixed), LibraryApp.run(fixed));
    }

    @Test
    void domainDependsOnlyOnAbstractionsAndHoldsNoStaticState() {
        Constructor<?> constructor = LoanService.class.getConstructors()[0];
        assertEquals(List.of(Clock.class, LoanRepository.class), List.of(constructor.getParameterTypes()));
        assertTrue(Modifier.isAbstract(Clock.class.getModifiers()));
        assertTrue(LoanRepository.class.isInterface());
        for (Field field : LoanService.class.getDeclaredFields()) {
            assertTrue(Modifier.isFinal(field.getModifiers()), field.getName());
        }
    }

    @RepeatedTest(50)
    void exactlyOneOfManyConcurrentCheckOutsWins() throws Exception {
        for (int round = 0; round < 20; round++) {
            LoanService shared = new LoanService(clock, new InMemoryLoanRepository());
            int threads = 6;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                CountDownLatch start = new CountDownLatch(1);
                AtomicInteger wins = new AtomicInteger();
                List<Future<?>> done = new java.util.ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    String member = "m" + i;
                    done.add(pool.submit(() -> {
                        start.await();
                        try {
                            shared.checkOut("b1", member);
                            wins.incrementAndGet();
                        } catch (IllegalStateException lost) {
                            // expected for every loser
                        }
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> f : done) {
                    f.get(10, TimeUnit.SECONDS);
                }
                assertEquals(1, wins.get(), "round " + round);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void staticVersionCannotControlTimeAndLeaksStateBetweenTests() {
        StaticLoanService.resetForTests();
        try {
            Instant before = Instant.now();
            Loan loan = StaticLoanService.checkOut("b1", "asha");
            Instant after = Instant.now();

            assertFalse(loan.dueAt().isBefore(before.plus(Duration.ofDays(14))), "only a range can be asserted");
            assertFalse(loan.dueAt().isAfter(after.plus(Duration.ofDays(14))));
            assertThrows(IllegalStateException.class, () -> StaticLoanService.checkOut("b1", "ben"));
            assertEquals(1, StaticLoanService.loanCount(), "state survives until someone remembers to reset");
        } finally {
            StaticLoanService.resetForTests();
        }
    }
}
