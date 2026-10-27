package lld.cases.payments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.cases.payments.FakeGateway.Script;
import lld.cases.payments.demo.NaiveRetryCharger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentServiceTest {
    private static final Currency USD = Currency.getInstance("USD");

    private FakeGateway gateway;
    private Ledger ledger;
    private PaymentService service;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        ledger = new Ledger(USD);
        service = new PaymentService(gateway, ledger);
    }

    private static Money usd(long minor) {
        return new Money(USD, minor);
    }

    private PaymentId authorized(String key, long minor) {
        PaymentResult result = service.authorize(key, usd(minor));
        assertEquals(PaymentStatus.AUTHORIZED, result.payment().status());
        return result.payment().id();
    }

    @Test
    void happyPathPostsBalancedEntriesAndNetsRefunds() {
        PaymentId id = authorized("auth-1", 1000);

        PaymentResult capture = service.capture("cap-1", id, usd(1000));
        PaymentResult partialRefund = service.refund("ref-1", id, usd(300));

        assertEquals(PaymentStatus.CAPTURED, capture.payment().status());
        assertEquals(PaymentStatus.CAPTURED, partialRefund.payment().status());
        assertEquals(usd(300), partialRefund.payment().refunded());
        assertEquals(700, ledger.balance(Account.PROCESSOR_CLEARING));
        assertEquals(-1000, ledger.balance(Account.MERCHANT_REVENUE));
        assertEquals(300, ledger.balance(Account.REFUNDS));
        assertEquals(ledger.totalDebits(), ledger.totalCredits());
        assertEquals(2, ledger.entriesFor(id).size());

        PaymentResult rest = service.refund("ref-2", id, usd(700));
        assertEquals(PaymentStatus.REFUNDED, rest.payment().status());
        assertEquals(0, ledger.balance(Account.PROCESSOR_CLEARING));
    }

    @Test
    void declinedAuthorizationIsTerminalAndPostsNothing() {
        gateway.enqueue(Script.DECLINE);

        PaymentResult result = service.authorize("auth-1", usd(500));

        assertEquals(PaymentStatus.DECLINED, result.payment().status());
        assertEquals(OperationStatus.DECLINED, result.operation().status());
        assertEquals("card declined", result.operation().detail());
        assertThrows(IllegalPaymentStateException.class, () -> service.capture("cap", result.payment().id(), usd(500)));
        assertEquals(0, ledger.entries().size());
    }

    @Test
    void illegalTransitionsAndAmountsAreRejectedWithoutSideEffects() {
        PaymentId id = authorized("auth-1", 1000);

        assertThrows(IllegalPaymentStateException.class, () -> service.refund("r0", id, usd(1)), "refund before capture");
        assertThrows(IllegalArgumentException.class, () -> service.capture("c0", id, usd(1001)), "capture above authorization");
        service.capture("c1", id, usd(900));
        assertThrows(IllegalPaymentStateException.class, () -> service.capture("c2", id, usd(100)), "second capture");
        assertThrows(IllegalArgumentException.class, () -> service.refund("r1", id, usd(901)), "refund above capture");
        assertThrows(IllegalArgumentException.class, () -> service.refund("r2", id, Money.of("EUR", 5)), "wrong currency");
        assertThrows(UnknownPaymentException.class, () -> service.capture("c3", new PaymentId(99), usd(1)));
        assertEquals(900, gateway.appliedMinor(OperationKind.CAPTURE));
        assertEquals(1, ledger.entries().size());
        assertEquals(1000, gateway.appliedMinor(OperationKind.AUTHORIZE));
    }

    @Test
    void repeatedKeyReplaysTheFirstOutcomeWithoutCallingTheGatewayAgain() {
        PaymentResult first = service.authorize("auth-1", usd(1000));
        PaymentResult second = service.authorize("auth-1", usd(1000));

        assertFalse(first.replayed());
        assertTrue(second.replayed());
        assertEquals(first.payment().id(), second.payment().id());
        assertEquals(1, gateway.submitCalls());

        PaymentId id = first.payment().id();
        service.capture("cap-1", id, usd(1000));
        PaymentResult replayedCapture = service.capture("cap-1", id, usd(1000));
        assertTrue(replayedCapture.replayed());
        assertEquals(PaymentStatus.CAPTURED, replayedCapture.payment().status());
        assertEquals(1, ledger.entries().size());
        assertEquals(2, gateway.submitCalls());
    }

    @Test
    void reusingAKeyForADifferentRequestIsAConflict() {
        PaymentId id = authorized("k", 1000);

        assertThrows(IdempotencyConflictException.class, () -> service.authorize("k", usd(999)));
        assertThrows(IdempotencyConflictException.class, () -> service.capture("k", id, usd(1000)));
        assertEquals(1, gateway.submitCalls());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   "})
    void blankKeysAreRejected(String key) {
        assertThrows(IllegalArgumentException.class, () -> service.authorize(key, usd(1)));
    }

    @Test
    void overlongKeyAndNonPositiveAmountAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.authorize("k".repeat(256), usd(1)));
        assertThrows(IllegalArgumentException.class, () -> service.authorize("k", usd(0)));
        assertThrows(IllegalArgumentException.class, () -> Money.of("USD", -1));
        assertThrows(ArithmeticException.class, () -> usd(Long.MAX_VALUE).plus(usd(1)));
    }

    @Test
    void timeoutAfterTheGatewayAppliedItNeverChargesTwiceOnRetry() {
        gateway.enqueue(Script.APPLY_THEN_TIMEOUT);

        PaymentResult first = service.authorize("auth-1", usd(1000));

        assertEquals(OperationStatus.IN_DOUBT, first.operation().status());
        assertTrue(first.payment().inDoubt());
        assertEquals(PaymentStatus.NEW, first.payment().status());
        assertThrows(OperationInDoubtException.class, () -> service.capture("cap-1", first.payment().id(), usd(1000)));

        PaymentResult retry = service.authorize("auth-1", usd(1000));

        assertTrue(retry.replayed());
        assertEquals(OperationStatus.APPROVED, retry.operation().status());
        assertEquals(PaymentStatus.AUTHORIZED, retry.payment().status());
        assertEquals(1, gateway.effects(), "exactly one real authorization");
        assertEquals(1, gateway.submitCalls(), "the retry looked the token up instead of re-sending");
    }

    @Test
    void lostRequestIsResentWithTheSameTokenAfterLookupSaysNeverReceived() {
        gateway.enqueue(Script.LOSE_REQUEST);
        PaymentResult first = service.authorize("auth-1", usd(1000));
        assertEquals(OperationStatus.IN_DOUBT, first.operation().status());

        PaymentResult retry = service.authorize("auth-1", usd(1000));

        assertEquals(OperationStatus.APPROVED, retry.operation().status());
        assertEquals(1, gateway.effects());
        assertEquals(2, gateway.submitCalls());
        assertEquals(1, new HashSet<>(gateway.submittedTokens()).size(), "one token across both sends");
    }

    @Test
    void unavailableLookupKeepsTheOperationInDoubtWithoutResending() {
        gateway.enqueue(Script.APPLY_THEN_TIMEOUT);
        PaymentResult first = service.authorize("auth-1", usd(1000));
        gateway.lookupAvailable(false);

        PaymentResult retry = service.authorize("auth-1", usd(1000));

        assertEquals(OperationStatus.IN_DOUBT, retry.operation().status());
        assertEquals("status endpoint unavailable", retry.operation().detail());
        assertEquals(1, gateway.submitCalls());

        gateway.lookupAvailable(true);
        PaymentResult resolved = service.resolve(first.payment().id());
        assertEquals(OperationStatus.APPROVED, resolved.operation().status());
        assertEquals(1, gateway.effects());
        assertThrows(IllegalPaymentStateException.class, () -> service.resolve(first.payment().id()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"THROW_BEFORE_APPLY", "THROW_AFTER_APPLY"})
    void gatewayExceptionsBecomeVisibleUnknownOutcomesNotDeclines(String scriptName) {
        gateway.enqueue(Script.valueOf(scriptName));

        PaymentResult result = service.authorize("auth-1", usd(1000));

        assertEquals(OperationStatus.IN_DOUBT, result.operation().status());
        assertTrue(result.operation().detail().contains("IllegalStateException"), result.operation().detail());
        PaymentResult retry = service.authorize("auth-1", usd(1000));
        assertEquals(OperationStatus.APPROVED, retry.operation().status());
        assertEquals(1, gateway.effects());
    }

    @Test
    void naiveFreshTokenRetryDoublesTheChargeWhichTheServiceAvoids() {
        gateway.enqueue(Script.APPLY_THEN_TIMEOUT, Script.APPLY_THEN_TIMEOUT, Script.APPLY_THEN_TIMEOUT);

        PaymentGateway.Outcome outcome = new NaiveRetryCharger(gateway).charge(usd(1000));

        assertTrue(outcome instanceof PaymentGateway.Unknown);
        assertEquals(3, gateway.effects(), "documented failure: every blind retry charged again");
    }

    @Test
    void journalEntriesMustBalance() {
        PaymentId id = new PaymentId(1);
        assertThrows(IllegalArgumentException.class, () -> new JournalEntry(id, "x", List.of(
                new Posting(Account.PROCESSOR_CLEARING, Side.DEBIT, usd(10)),
                new Posting(Account.MERCHANT_REVENUE, Side.CREDIT, usd(9)))));
        assertThrows(IllegalArgumentException.class, () -> new JournalEntry(id, "x", List.of(
                new Posting(Account.PROCESSOR_CLEARING, Side.DEBIT, usd(10)))));
        assertThrows(IllegalArgumentException.class, () -> new JournalEntry(id, "x", List.of(
                new Posting(Account.PROCESSOR_CLEARING, Side.DEBIT, usd(10)),
                new Posting(Account.MERCHANT_REVENUE, Side.CREDIT, Money.of("EUR", 10)))));
        assertThrows(IllegalArgumentException.class, () -> new Posting(Account.REFUNDS, Side.DEBIT, usd(0)));
        assertThrows(IllegalArgumentException.class, () -> ledger.append(new JournalEntry(id, "eur", List.of(
                new Posting(Account.PROCESSOR_CLEARING, Side.DEBIT, Money.of("EUR", 10)),
                new Posting(Account.MERCHANT_REVENUE, Side.CREDIT, Money.of("EUR", 10))))));
    }

    @Test
    void seededRandomWorkloadKeepsTheLedgerBalancedAndConvergesToTheGateway() {
        long seed = 4242L;
        SplittableRandom random = new SplittableRandom(seed);
        Script[] scripts = Script.values();
        List<PaymentId> ids = new ArrayList<>();
        int keyCounter = 0;
        for (int step = 0; step < 600; step++) {
            String context = "seed=" + seed + " step=" + step;
            gateway.enqueue(scripts[random.nextInt(scripts.length)]);
            try {
                int action = random.nextInt(5);
                if (action == 0 || ids.isEmpty()) {
                    ids.add(service.authorize("k" + keyCounter++, usd(100 + random.nextInt(900))).payment().id());
                } else {
                    PaymentId id = ids.get(random.nextInt(ids.size()));
                    Payment current = service.payment(id).orElseThrow();
                    String key = "k" + keyCounter++;
                    switch (action) {
                        case 1 -> service.capture(key, id, usd(1 + random.nextLong(Math.max(1, current.authorized().minor()))));
                        case 2 -> service.refund(key, id, usd(1 + random.nextLong(Math.max(1, current.captured().minor()))));
                        case 3 -> service.resolve(id);
                        default -> {
                            List<Operation> operations = service.operations(id);
                            Operation op = operations.get(random.nextInt(operations.size()));
                            switch (op.kind()) {
                                case AUTHORIZE -> service.authorize(op.key(), op.amount());
                                case CAPTURE -> service.capture(op.key(), id, op.amount());
                                case REFUND -> service.refund(op.key(), id, op.amount());
                            }
                        }
                    }
                }
            } catch (PaymentException | IllegalArgumentException expectedRejection) {
                // illegal commands are rejected; the invariants below must still hold
            }
            assertEquals(ledger.totalDebits(), ledger.totalCredits(), context);
        }
        gateway.lookupAvailable(true);
        for (PaymentId id : ids) {
            while (service.payment(id).orElseThrow().inDoubt()) {
                service.resolve(id);
            }
        }
        long captured = 0;
        long refunded = 0;
        for (PaymentId id : ids) {
            Payment payment = service.payment(id).orElseThrow();
            captured += payment.captured().minor();
            refunded += payment.refunded().minor();
        }
        assertEquals(gateway.appliedMinor(OperationKind.CAPTURE), captured, "service converged to gateway captures");
        assertEquals(gateway.appliedMinor(OperationKind.REFUND), refunded, "service converged to gateway refunds");
        assertEquals(captured - refunded, ledger.balance(Account.PROCESSOR_CLEARING));
        assertEquals(-captured, ledger.balance(Account.MERCHANT_REVENUE));
        assertEquals(refunded, ledger.balance(Account.REFUNDS));
    }

    @RepeatedTest(50)
    @Timeout(30)
    void identicalConcurrentRequestsExecuteExactlyOnce() throws Exception {
        FakeGateway localGateway = new FakeGateway();
        Ledger localLedger = new Ledger(USD);
        PaymentService shared = new PaymentService(localGateway, localLedger);
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<PaymentResult>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return shared.authorize("same-key", usd(1000));
                }));
            }
            Set<PaymentId> distinct = new HashSet<>();
            int firsts = 0;
            for (Future<PaymentResult> result : results) {
                PaymentResult value = result.get(10, TimeUnit.SECONDS);
                distinct.add(value.payment().id());
                assertEquals(PaymentStatus.AUTHORIZED, value.payment().status());
                if (!value.replayed()) {
                    firsts++;
                }
            }
            assertEquals(1, distinct.size());
            assertEquals(1, firsts);
            assertEquals(1, localGateway.submitCalls());
        } finally {
            pool.shutdownNow();
        }
    }

    @RepeatedTest(50)
    @Timeout(30)
    void concurrentRefundsCannotExceedTheCapturedAmount() throws Exception {
        PaymentId id = authorized("auth", 100);
        service.capture("cap", id, usd(100));
        int threads = 6;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String key = "refund-" + i;
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        service.refund(key, id, usd(40));
                        return true;
                    } catch (IllegalArgumentException | IllegalPaymentStateException refused) {
                        return false;
                    }
                }));
            }
            int accepted = 0;
            for (Future<Boolean> result : results) {
                try {
                    if (result.get(10, TimeUnit.SECONDS)) {
                        accepted++;
                    }
                } catch (ExecutionException failure) {
                    throw new AssertionError(failure.getCause());
                }
            }
            assertEquals(2, accepted);
            assertEquals(usd(80), service.payment(id).orElseThrow().refunded());
            assertEquals(80, ledger.balance(Account.REFUNDS));
            assertEquals(ledger.totalDebits(), ledger.totalCredits());
            assertNotEquals(PaymentStatus.REFUNDED, service.payment(id).orElseThrow().status());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(30)
    void duplicateArrivingWhileTheFirstCallIsInsideTheGatewayWaitsAndReplays() throws Exception {
        CountDownLatch insideGateway = new CountDownLatch(1);
        CountDownLatch letGatewayReturn = new CountDownLatch(1);
        FakeGateway inner = new FakeGateway();
        PaymentGateway pausing = new PaymentGateway() {
            @Override
            public Outcome submit(GatewayRequest request) {
                insideGateway.countDown();
                awaitLatch(letGatewayReturn);
                return inner.submit(request);
            }

            @Override
            public Lookup lookup(String token) {
                return inner.lookup(token);
            }
        };
        PaymentService paused = new PaymentService(pausing, new Ledger(USD));
        Thread[] duplicate = new Thread[1];
        ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
            Thread t = new Thread(runnable);
            t.setDaemon(true);
            return t;
        });
        try {
            Future<PaymentResult> first = pool.submit(() -> paused.authorize("same-key", usd(1000)));
            awaitLatch(insideGateway);
            Future<PaymentResult> second = pool.submit(() -> {
                duplicate[0] = Thread.currentThread();
                return paused.authorize("same-key", usd(1000));
            });
            long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((duplicate[0] == null || duplicate[0].getState() != Thread.State.WAITING) && System.nanoTime() < giveUp) {
                Thread.onSpinWait();
            }
            assertEquals(Thread.State.WAITING, duplicate[0].getState(), "the duplicate is parked on the payment lock");
            assertEquals(0, inner.submitCalls(), "nothing reached the gateway while the first call is paused");
            letGatewayReturn.countDown();

            PaymentResult original = first.get(5, TimeUnit.SECONDS);
            PaymentResult replay = second.get(5, TimeUnit.SECONDS);
            assertFalse(original.replayed());
            assertTrue(replay.replayed());
            assertEquals(original.payment().id(), replay.payment().id());
            assertEquals(OperationStatus.APPROVED, replay.operation().status());
            assertEquals(1, inner.submitCalls());
            assertEquals(1, inner.effects());
        } finally {
            letGatewayReturn.countDown();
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
