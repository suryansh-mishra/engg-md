package lld.m05.stateandmediator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lld.m05.stateandmediator.ShipmentState.IllegalTransitionException;
import lld.m05.stateandmediator.demo.FlagShipment;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class StateAndMediatorTest {
    private static final class Peer implements Participant {
        private final String name;
        private final List<String> inbox = new CopyOnWriteArrayList<>();

        Peer(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void receive(String from, String text) {
            inbox.add(from + ": " + text);
        }
    }

    @Test
    void happyPathWalksCreatedPackedShippedDelivered() {
        Shipment s = new Shipment();
        assertInstanceOf(ShipmentState.Created.class, s.state());
        s.pack();
        s.ship("TRK-1");
        assertEquals("TRK-1", s.trackingNumber());
        s.deliver();
        assertEquals("DELIVERED", s.state().name());
        assertNull(s.trackingNumber());
    }

    @Test
    void illegalOperationsAreRefusedAndLeaveTheStateUnchanged() {
        Shipment s = new Shipment();
        IllegalTransitionException e = assertThrows(IllegalTransitionException.class, () -> s.ship("T"));
        assertEquals("ship is not allowed in state CREATED", e.getMessage());
        s.pack();
        s.ship("T");
        assertThrows(IllegalTransitionException.class, s::cancel);
        assertEquals("SHIPPED", s.state().name());
        s.deliver();
        assertThrows(IllegalTransitionException.class, s::pack);
        assertEquals("DELIVERED", s.state().name());
    }

    @Test
    void invalidArgumentLeavesThePackedStateInPlace() {
        Shipment s = new Shipment();
        s.pack();
        assertThrows(IllegalArgumentException.class, () -> s.ship(" "));
        assertThrows(IllegalArgumentException.class, () -> s.ship(null));
        assertEquals("PACKED", s.state().name());
        s.cancel();
        assertEquals("CANCELLED", s.state().name());
        assertThrows(IllegalTransitionException.class, s::pack);
    }

    @Test
    void flagVersionCanReachAnImpossibleCombination() {
        FlagShipment flags = new FlagShipment();
        flags.pack();
        flags.ship();
        flags.cancel();
        assertTrue(flags.impossible());
    }

    @RepeatedTest(50)
    void ofTwoConcurrentShipCallsExactlyOneSucceeds() throws Exception {
        Shipment s = new Shipment();
        s.pack();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            AtomicInteger ok = new AtomicInteger();
            AtomicInteger refused = new AtomicInteger();
            List<Future<?>> done = new ArrayList<>();
            for (String tracking : List.of("A", "B")) {
                done.add(pool.submit(() -> {
                    go.await();
                    try {
                        s.ship(tracking);
                        ok.incrementAndGet();
                    } catch (IllegalTransitionException e) {
                        refused.incrementAndGet();
                    }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : done) {
                f.get(5, TimeUnit.SECONDS);
            }
            assertEquals(1, ok.get());
            assertEquals(1, refused.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void roomDeliversToEveryoneButTheSenderAndDirectGoesToOne() {
        ChatRoom room = new ChatRoom(List.of());
        Peer ann = new Peer("ann");
        Peer bob = new Peer("bob");
        Peer cy = new Peer("cy");
        room.join(ann);
        room.join(bob);
        room.join(cy);
        ChatRoom.Delivery d = room.post("ann", "hi");
        assertEquals(List.of("bob", "cy"), d.delivered());
        room.direct("bob", "cy", "psst");
        assertEquals(List.of("ann: hi"), bob.inbox);
        assertEquals(List.of("ann: hi", "bob: psst"), cy.inbox);
        assertTrue(ann.inbox.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> room.join(new Peer("ann")));
        assertThrows(IllegalArgumentException.class, () -> room.post("stranger", "x"));
    }

    @Test
    void aFailingReceiverIsReportedAndDoesNotStopTheOthers() {
        ChatRoom room = new ChatRoom(List.of());
        Peer ann = new Peer("ann");
        Peer cy = new Peer("cy");
        room.join(ann);
        room.join(new Participant() {
            public String name() {
                return "bad";
            }

            public void receive(String from, String text) {
                throw new IllegalStateException("inbox full");
            }
        });
        room.join(cy);
        ChatRoom.Delivery d = room.post("ann", "hi");
        assertEquals(List.of("cy"), d.delivered());
        assertEquals("inbox full", d.failed().get("bad").getMessage());
        assertEquals(List.of("ann: hi"), cy.inbox);
    }

    @Test
    void policiesLiveOutsideTheRoomAndCanVetoBeforeDelivery() {
        MessagePolicy noShouting = (sender, text) ->
                text.equals(text.toUpperCase()) && text.chars().anyMatch(Character::isLetter)
                        ? Optional.of("shouting") : Optional.empty();
        ChatRoom room = new ChatRoom(List.of(noShouting));
        Peer bob = new Peer("bob");
        room.join(new Peer("ann"));
        room.join(bob);
        ChatRoom.Delivery d = room.post("ann", "HELLO");
        assertEquals(Optional.of("shouting"), d.vetoed());
        assertTrue(bob.inbox.isEmpty());
        assertEquals(List.of("bob"), room.post("ann", "hello").delivered());
    }

    @Test
    void aParticipantMayLeaveOrReplyDuringDeliveryButEndlessRepliesAreStopped() {
        ChatRoom room = new ChatRoom(List.of());
        AtomicInteger echoes = new AtomicInteger();
        room.join(new Peer("ann"));
        room.join(new Participant() {
            public String name() {
                return "quitter";
            }

            public void receive(String from, String text) {
                room.leave("quitter");
            }
        });
        assertEquals(List.of("quitter"), room.post("ann", "one").delivered());
        assertFalse(room.post("ann", "two").delivered().contains("quitter"));

        room.join(new Participant() {
            public String name() {
                return "echo";
            }

            public void receive(String from, String text) {
                echoes.incrementAndGet();
                room.post("echo", text);
            }
        });
        room.join(new Participant() {
            public String name() {
                return "echo2";
            }

            public void receive(String from, String text) {
                room.post("echo2", text);
            }
        });
        room.post("ann", "loop");
        assertTrue(echoes.get() > 0 && echoes.get() <= ChatRoom.MAX_DEPTH);
    }
}
