package lld.m05.decoratorchainandpipelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PipelineTest {
    private static final QuoteService BASE = new CatalogQuote(Map.of(
            "pen", new BigDecimal("20.00"), "odd", new BigDecimal("9.99")));

    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2025-01-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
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

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void decoratorOrderChangesThePrice() {
        QuoteService discountThenFee = new Surcharge(new Discounted(BASE, 10), new BigDecimal("1.00"));
        QuoteService feeThenDiscount = new Discounted(new Surcharge(BASE, new BigDecimal("1.00")), 10);
        assertMoney("19.00", discountThenFee.quote("pen"));
        assertMoney("18.90", feeThenDiscount.quote("pen"));
    }

    @Test
    void roundingMustBeTheOutermostLayer() {
        QuoteService roundedLast = new RoundedToCents(new Discounted(BASE, 10));
        QuoteService roundedFirst = new Discounted(new RoundedToCents(BASE), 10);
        assertEquals(new BigDecimal("8.99"), roundedLast.quote("odd"));
        assertNotEquals(0, roundedFirst.quote("odd").compareTo(new BigDecimal("8.99")));
        assertEquals(new BigDecimal("8.9910"), roundedFirst.quote("odd"));
    }

    @Test
    void decoratorsKeepTheInterfaceAndPassFailuresThrough() {
        QuoteService stack = new RoundedToCents(new Surcharge(new Discounted(BASE, 10), BigDecimal.ONE));
        QuoteService plain = BASE;
        assertMoney("20.00", plain.quote("pen"));
        assertMoney("19.00", stack.quote("pen"));
        assertThrows(IllegalArgumentException.class, () -> stack.quote("nope"));
    }

    @Test
    void countingLayerSeesEveryCall() {
        CountingQuote counting = new CountingQuote(BASE);
        QuoteService stack = new Discounted(counting, 50);
        stack.quote("pen");
        stack.quote("odd");
        assertEquals(2, counting.calls());
    }

    private static Handler terminal(AtomicInteger calls) {
        return r -> {
            calls.incrementAndGet();
            return Response.ok("done:" + r.payload());
        };
    }

    @Test
    void middlewareRunsOutsideInAndUnwindsInside_Out() {
        List<String> trace = new ArrayList<>();
        Middleware a = (r, next) -> {
            trace.add("a-in");
            Response resp = next.handle(r);
            trace.add("a-out");
            return resp;
        };
        Middleware b = (r, next) -> {
            trace.add("b-in");
            Response resp = next.handle(r);
            trace.add("b-out");
            return resp;
        };
        Handler h = Pipeline.build(List.of(a, b), r -> {
            trace.add("terminal");
            return Response.ok("x");
        });
        h.handle(new Request("u", "p"));
        assertEquals(List.of("a-in", "b-in", "terminal", "b-out", "a-out"), trace);
    }

    @Test
    void validatingBeforeLimitingKeepsBadRequestsFromUsingUpTheQuota() {
        TestClock clock = new TestClock();
        AtomicInteger calls = new AtomicInteger();
        Handler good = Pipeline.build(
                List.of(new Validate(), new RateLimit(clock, Duration.ofMinutes(1), 2, 100)), terminal(calls));
        Request bad = new Request("bob", "x".repeat(Validate.MAX_PAYLOAD + 1));
        Request fine = new Request("bob", "hello");
        assertEquals(400, good.handle(bad).status());
        assertEquals(400, good.handle(bad).status());
        assertEquals(200, good.handle(fine).status());
        assertEquals(1, calls.get());
    }

    @Test
    void reorderingTheSameLinksChangesTheOutcome() {
        TestClock clock = new TestClock();
        AtomicInteger calls = new AtomicInteger();
        Handler reordered = Pipeline.build(
                List.of(new RateLimit(clock, Duration.ofMinutes(1), 2, 100), new Validate()), terminal(calls));
        Request bad = new Request("bob", "x".repeat(Validate.MAX_PAYLOAD + 1));
        Request fine = new Request("bob", "hello");
        assertEquals(400, reordered.handle(bad).status());
        assertEquals(400, reordered.handle(bad).status());
        assertEquals(429, reordered.handle(fine).status());
        assertEquals(0, calls.get());
    }

    @Test
    void auditOutermostSeesRejectionsAuditInnermostDoesNot() {
        List<String> outer = Collections.synchronizedList(new ArrayList<>());
        List<String> inner = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger calls = new AtomicInteger();
        Handler auditFirst = Pipeline.build(List.of(new Audit(outer), new Validate()), terminal(calls));
        Handler auditLast = Pipeline.build(List.of(new Validate(), new Audit(inner)), terminal(calls));
        Request bad = new Request(" ", "p");
        auditFirst.handle(bad);
        auditLast.handle(bad);
        assertEquals(List.of("  -> 400"), outer);
        assertEquals(List.of(), inner);
        assertEquals(0, calls.get());
    }

    @Test
    void auditRecordsAndRethrowsTerminalFailures() {
        List<String> log = new ArrayList<>();
        Handler h = Pipeline.build(List.of(new Audit(log)), r -> {
            throw new IllegalStateException("db down");
        });
        assertThrows(IllegalStateException.class, () -> h.handle(new Request("u", "p")));
        assertEquals(List.of("u -> error IllegalStateException"), log);
    }

    @Test
    void aLinkThatNeitherAnswersNorCallsNextDropsTheRequestSilently() {
        AtomicInteger calls = new AtomicInteger();
        Middleware forgetful = (r, next) -> Response.ok("accepted");
        Handler h = Pipeline.build(List.of(forgetful), terminal(calls));
        Response resp = h.handle(new Request("u", "p"));
        assertEquals(200, resp.status());
        assertEquals(0, calls.get());
    }

    @Test
    void limiterWindowResetsWhenTheClockAdvances() {
        TestClock clock = new TestClock();
        AtomicInteger calls = new AtomicInteger();
        Handler h = Pipeline.build(List.of(new RateLimit(clock, Duration.ofMinutes(1), 1, 10)), terminal(calls));
        Request r = new Request("amy", "p");
        assertEquals(200, h.handle(r).status());
        assertEquals(429, h.handle(r).status());
        clock.advance(Duration.ofMinutes(1));
        assertEquals(200, h.handle(r).status());
        assertEquals(2, calls.get());
    }

    @Test
    void limiterMemoryIsBoundedAndExpiredEntriesAreEvicted() {
        TestClock clock = new TestClock();
        RateLimit limit = new RateLimit(clock, Duration.ofMinutes(1), 5, 2);
        Handler h = Pipeline.build(List.of(limit), terminal(new AtomicInteger()));
        assertEquals(200, h.handle(new Request("a", "p")).status());
        assertEquals(200, h.handle(new Request("b", "p")).status());
        assertEquals(503, h.handle(new Request("c", "p")).status());
        assertEquals(2, limit.trackedUsers());
        clock.advance(Duration.ofMinutes(2));
        assertEquals(200, h.handle(new Request("c", "p")).status());
        assertEquals(1, limit.trackedUsers());
    }
}
