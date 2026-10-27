package lld.m11.dedupeoutboxandsideeffects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.m11.dedupeoutboxandsideeffects.Consumers.Mode;
import org.junit.jupiter.api.Test;

class OutboxAndDedupeTest {

    private static Crash crashAt(String target) {
        return point -> {
            if (point.equals(target)) {
                throw new SimulatedCrash(point);
            }
        };
    }

    @Test
    void orderAndOutboxRowCommitTogetherOrNotAtAll() {
        OutboxDb db = new OutboxDb();
        assertThrows(SimulatedCrash.class, () -> db.placeOrder("o1", 500, crashAt("before-commit")));
        assertFalse(db.hasOrder("o1"));
        assertEquals(0, db.outboxSize(), "a crash before commit leaves neither row");

        db.placeOrder("o1", 500, Crash.NEVER);
        assertTrue(db.hasOrder("o1"));
        assertEquals(1, db.unsent().size());
        assertThrows(IllegalStateException.class, () -> db.placeOrder("o1", 500, Crash.NEVER));
    }

    @Test
    void dualWriteLeavesAnOrderWithoutAnEventOrAnEventWithoutAnOrder() {
        OutboxDb orderFirst = new OutboxDb();
        FakeProvider p1 = new FakeProvider(false, 0);
        assertThrows(SimulatedCrash.class,
                () -> new DualWriteOrderFlow(orderFirst, p1).place("o1", 5, false, crashAt("between-steps")));
        assertTrue(orderFirst.hasOrder("o1"));
        assertEquals(0, p1.effectCount(), "order exists, customer never notified, and nothing records that");

        OutboxDb eventFirst = new OutboxDb();
        FakeProvider p2 = new FakeProvider(false, 0);
        assertThrows(SimulatedCrash.class,
                () -> new DualWriteOrderFlow(eventFirst, p2).place("o2", 5, true, crashAt("between-steps")));
        assertFalse(eventFirst.hasOrder("o2"));
        assertEquals(1, p2.effectCount(), "customer notified about an order that does not exist");
    }

    @Test
    void relayDeliversEachRowOnceInTheHappyPathAndMarksIt() {
        OutboxDb db = new OutboxDb();
        db.placeOrder("o1", 5, Crash.NEVER);
        db.placeOrder("o2", 7, Crash.NEVER);
        FakeProvider provider = new FakeProvider(false, 0);
        OutboxRelay relay = new OutboxRelay(db, provider);
        assertEquals(2, relay.runOnce(Crash.NEVER));
        assertEquals(0, relay.runOnce(Crash.NEVER), "sent rows are not picked up again");
        assertEquals(2, provider.effectCount());
    }

    @Test
    void crashBetweenSendAndMarkMakesTheNextRelaySendAgain() {
        OutboxDb db = new OutboxDb();
        db.placeOrder("o1", 5, Crash.NEVER);
        FakeProvider provider = new FakeProvider(false, 0);
        assertThrows(SimulatedCrash.class, () -> new OutboxRelay(db, provider).runOnce(crashAt("after-send-before-mark")));
        assertEquals(1, db.unsent().size(), "the row is still pending although the provider already acted");

        new OutboxRelay(db, provider).runOnce(Crash.NEVER);
        assertEquals(2, provider.attempts());
        assertEquals(2, provider.effectCount(), "at-least-once delivery: a duplicate effect, not exactly-once");
    }

    @Test
    void anUnknownOutcomeIsRetriedAndOnlyAProviderThatHonoursTheKeyAbsorbsTheDuplicate() {
        for (boolean honour : new boolean[] {false, true}) {
            OutboxDb db = new OutboxDb();
            db.placeOrder("o1", 5, Crash.NEVER);
            FakeProvider provider = new FakeProvider(honour, 1);
            OutboxRelay relay = new OutboxRelay(db, provider);
            assertThrows(UnknownOutcomeException.class, () -> relay.runOnce(Crash.NEVER));
            assertEquals(1, db.unsent().size());
            relay.runOnce(Crash.NEVER);
            assertEquals(2, provider.attempts());
            assertEquals(honour ? 1 : 2, provider.effectCount(), "honourKey=" + honour);
        }
    }

    @Test
    void twoRelayInstancesThatBothReadTheSameRowBothSendItBecauseNothingClaimsTheRow() throws Exception {
        OutboxDb db = new OutboxDb();
        db.placeOrder("o1", 5, Crash.NEVER);
        FakeProvider provider = new FakeProvider(false, 0);
        CyclicBarrier bothRead = new CyclicBarrier(2);
        Crash rendezvous = point -> {
            if (point.equals("before-send")) {
                try {
                    bothRead.await(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> new OutboxRelay(db, provider).runOnce(rendezvous)));
            }
            for (Future<Integer> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(2, provider.effectCount(), "an in-process lock or a thread pool is not a claim on a durable row");
    }

    @Test
    void dedupeFirstLosesTheEffectEffectFirstDuplicatesItAndAtomicIsExact() {
        ConsumerStore dedupeFirst = new ConsumerStore();
        assertThrows(SimulatedCrash.class,
                () -> Consumers.handle(dedupeFirst, Mode.DEDUPE_FIRST, "m1", 10, crashAt("between-dedupe-and-effect")));
        Consumers.handle(dedupeFirst, Mode.DEDUPE_FIRST, "m1", 10, Crash.NEVER);
        assertEquals(0, dedupeFirst.total(), "redelivery was suppressed; the effect never happened");

        ConsumerStore effectFirst = new ConsumerStore();
        assertThrows(SimulatedCrash.class,
                () -> Consumers.handle(effectFirst, Mode.EFFECT_FIRST, "m1", 10, crashAt("between-effect-and-dedupe")));
        Consumers.handle(effectFirst, Mode.EFFECT_FIRST, "m1", 10, Crash.NEVER);
        assertEquals(20, effectFirst.total(), "the effect ran twice");

        ConsumerStore atomic = new ConsumerStore();
        assertThrows(SimulatedCrash.class,
                () -> Consumers.handle(atomic, Mode.ATOMIC, "m1", 10, crashAt("before-commit")));
        assertEquals(0, atomic.total());
        Consumers.handle(atomic, Mode.ATOMIC, "m1", 10, Crash.NEVER);
        Consumers.handle(atomic, Mode.ATOMIC, "m1", 10, Crash.NEVER);
        assertEquals(10, atomic.total(), "crash before commit retried once; later redelivery ignored");
    }

    @Test
    void dedupeThatLivesOnlyInMemoryOrExpiresTooEarlyAllowsDuplicates() {
        ConsumerStore store = new ConsumerStore();
        new ConsumerStore.VolatileDedupe(store).handle("m1", 10);
        new ConsumerStore.VolatileDedupe(store).handle("m1", 10); // new instance = restarted process
        assertEquals(20, store.total());

        ConsumerStore durable = new ConsumerStore();
        Consumers.handle(durable, Mode.ATOMIC, "m1", 10, Crash.NEVER);
        Consumers.handle(durable, Mode.ATOMIC, "m1", 10, Crash.NEVER);
        assertEquals(10, durable.total(), "a durable dedupe row survives restarts");
        durable.forget("m1"); // retention job ran before the last possible redelivery
        Consumers.handle(durable, Mode.ATOMIC, "m1", 10, Crash.NEVER);
        assertEquals(20, durable.total(), "retention must outlast the longest redelivery window");
    }

    @Test
    void atLeastOnceRelayPlusAtomicConsumerDedupeGivesOneEffectDespiteACrashAfterSend() {
        OutboxDb db = new OutboxDb();
        db.placeOrder("o1", 25, Crash.NEVER);
        ConsumerStore consumer = new ConsumerStore();
        List<String> wire = new ArrayList<>();
        Provider broker = (key, amount) -> {
            wire.add(key);
            Consumers.handle(consumer, Mode.ATOMIC, key, amount, Crash.NEVER);
        };
        assertThrows(SimulatedCrash.class, () -> new OutboxRelay(db, broker).runOnce(crashAt("after-send-before-mark")));
        new OutboxRelay(db, broker).runOnce(Crash.NEVER);
        assertEquals(List.of("evt-o1", "evt-o1"), wire, "the message crossed the wire twice");
        assertEquals(25, consumer.total(), "the effect happened once");
        assertEquals(0, db.unsent().size());
    }
}
