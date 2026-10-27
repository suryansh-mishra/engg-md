package lld.m06.idempotentcommandsandrequestids;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

class IdempotentChargeTest {

    private static final Duration RETENTION = Duration.ofHours(24);

    /** Test-only adjustable clock; thread-safe because Clock implementations must be. */
    private static final class AdjustableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2025-01-01T00:00:00Z"));

        void advance(Duration d) {
            now.updateAndGet(i -> i.plus(d));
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
            return now.get();
        }
    }

    private static final class CountingGateway implements Gateway {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public String charge(String accountId, long amountMinor, String currency) {
            return "p" + calls.incrementAndGet();
        }
    }

    private static ChargeRequest request(String key, long amount) {
        return new ChargeRequest(key, "acct-1", amount, "EUR");
    }

    @Test
    void sameKeySameRequestReplaysTheSameImmutableReceiptWithoutCallingTheGatewayAgain() {
        CountingGateway gateway = new CountingGateway();
        ChargeService service = new ChargeService(new AdjustableClock(), RETENTION, gateway);
        ChargeReceipt first = service.charge(request("k1", 500));
        ChargeReceipt replay = service.charge(request("k1", 500));
        assertSame(first, replay);
        assertEquals(1, gateway.calls.get());
        assertEquals(500, first.amountMinor());
    }

    @Test
    void sameKeyWithDifferentRequestConflictsAndNeverExecutes() {
        CountingGateway gateway = new CountingGateway();
        ChargeService service = new ChargeService(new AdjustableClock(), RETENTION, gateway);
        service.charge(request("k1", 500));
        assertThrows(IdempotencyConflictException.class, () -> service.charge(request("k1", 501)));
        assertThrows(IdempotencyConflictException.class,
                () -> service.charge(new ChargeRequest("k1", "acct-2", 500, "EUR")));
        assertEquals(1, gateway.calls.get());
    }

    @Test
    void differentKeysAreDifferentLogicalRequestsEvenWithIdenticalContent() {
        CountingGateway gateway = new CountingGateway();
        ChargeService service = new ChargeService(new AdjustableClock(), RETENTION, gateway);
        ChargeReceipt a = service.charge(request("k1", 500));
        ChargeReceipt b = service.charge(request("k2", 500));
        assertNotEquals(a.receiptId(), b.receiptId());
        assertEquals(2, gateway.calls.get());
    }

    @Test
    void retentionLifecycleReplaysBeforeExpiryAndTreatsTheKeyAsNewAtExpiry() {
        AdjustableClock clock = new AdjustableClock();
        CountingGateway gateway = new CountingGateway();
        ChargeService service = new ChargeService(clock, RETENTION, gateway);
        ChargeReceipt first = service.charge(request("k1", 500));
        clock.advance(RETENTION.minusNanos(1));
        assertSame(first, service.charge(request("k1", 500)), "still inside the window");
        clock.advance(Duration.ofNanos(1));
        ChargeReceipt again = service.charge(request("k1", 500));
        assertNotEquals(first.receiptId(), again.receiptId(), "expired key behaves like a first-time key");
        assertEquals(2, gateway.calls.get());
        clock.advance(Duration.ofSeconds(1));
        assertEquals(500, service.charge(request("k1", 500)).amountMinor(), "re-registered with a fresh window");
    }

    @Test
    void conflictCheckEndsWithTheRetentionWindow() {
        AdjustableClock clock = new AdjustableClock();
        ChargeService service = new ChargeService(clock, RETENTION, new CountingGateway());
        service.charge(request("k1", 500));
        clock.advance(RETENTION);
        assertEquals(700, service.charge(request("k1", 700)).amountMinor(),
                "after pruning the service can no longer detect reuse: retention is part of the contract");
    }

    @Test
    void purgeExpiredRemovesOnlyCompletedEntriesPastTheirDeadline() {
        AdjustableClock clock = new AdjustableClock();
        ChargeService service = new ChargeService(clock, RETENTION, new CountingGateway());
        service.charge(request("old", 100));
        clock.advance(Duration.ofHours(23));
        service.charge(request("young", 100));
        clock.advance(Duration.ofHours(2));
        assertEquals(1, service.purgeExpired());
        assertEquals(1, service.trackedKeys());
    }

    @Test
    void gatewayFailureReleasesTheClaimButCannotKnowIfTheProviderActed() {
        AtomicInteger applied = new AtomicInteger();
        AtomicInteger attempts = new AtomicInteger();
        Gateway flaky = (account, amount, currency) -> {
            applied.incrementAndGet();
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("timeout after the provider already captured");
            }
            return "p";
        };
        ChargeService service = new ChargeService(new AdjustableClock(), RETENTION, flaky);
        assertThrows(IllegalStateException.class, () -> service.charge(request("k1", 500)));
        service.charge(request("k1", 500));
        assertEquals(2, applied.get(), "in-process dedupe alone double-charges; the key must also reach the provider");
        assertEquals(1, service.trackedKeys());
    }

    @Test
    void restartForgetsEverythingSoTheSameKeyChargesAgain() {
        CountingGateway gateway = new CountingGateway();
        AdjustableClock clock = new AdjustableClock();
        new ChargeService(clock, RETENTION, gateway).charge(request("k1", 500));
        new ChargeService(clock, RETENTION, gateway).charge(request("k1", 500));
        assertEquals(2, gateway.calls.get());
    }

    @RepeatedTest(50)
    void duplicateArrivingWhileTheFirstIsInFlightIsToldToRetryNotExecutedTwice() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        Gateway blocking = (account, amount, currency) -> {
            calls.incrementAndGet();
            inside.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("test never released the gateway");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return "p";
        };
        ChargeService service = new ChargeService(new AdjustableClock(), RETENTION, blocking);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ChargeReceipt> first = pool.submit(() -> service.charge(request("k1", 500)));
            assertTrue(inside.await(5, TimeUnit.SECONDS));
            assertThrows(RequestInProgressException.class, () -> service.charge(request("k1", 500)));
            assertThrows(IdempotencyConflictException.class, () -> service.charge(request("k1", 999)),
                    "a different request is a conflict even while the first is running");
            release.countDown();
            ChargeReceipt done = first.get(5, TimeUnit.SECONDS);
            assertSame(done, service.charge(request("k1", 500)));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    void manyConcurrentDuplicatesProduceExactlyOneGatewayCall() throws Exception {
        int callers = 8;
        CountingGateway gateway = new CountingGateway();
        ChargeService service = new ChargeService(new AdjustableClock(), RETENTION, gateway);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            CyclicBarrier barrier = new CyclicBarrier(callers);
            List<Future<ChargeReceipt>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        return service.charge(request("k1", 500));
                    } catch (RequestInProgressException tellsCallerToRetry) {
                        return null;
                    }
                }));
            }
            for (Future<ChargeReceipt> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            assertEquals(1, gateway.calls.get());
            assertEquals("p1", service.charge(request("k1", 500)).receiptId().substring(5));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void keyAndAmountArePreconditions() {
        assertThrows(NullPointerException.class, () -> request(null, 1));
        assertThrows(IllegalArgumentException.class, () -> request(" ", 1));
        assertThrows(IllegalArgumentException.class, () -> request("x".repeat(256), 1));
        assertThrows(IllegalArgumentException.class, () -> request("k", 0));
        assertEquals(255, request("x".repeat(255), 1).idempotencyKey().length());
    }
}
