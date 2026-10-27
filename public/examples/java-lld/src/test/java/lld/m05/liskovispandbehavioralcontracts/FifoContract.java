package lld.m05.liskovispandbehavioralcontracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/**
 * The reusable behavioral contract of {@link Fifo}. Each check takes a factory so the same
 * assertions run against any implementation, and against deliberately broken ones.
 */
final class FifoContract {
    private FifoContract() {
    }

    static final Map<String, Consumer<IntFunction<Fifo<String>>>> CHECKS = new LinkedHashMap<>();

    static {
        CHECKS.put("acceptedElementsComeBackOldestFirst", factory -> {
            Fifo<String> fifo = factory.apply(3);
            assertTrue(fifo.offer("a"));
            assertTrue(fifo.offer("b"));
            assertTrue(fifo.offer("c"));
            assertEquals(Optional.of("a"), fifo.poll());
            assertEquals(Optional.of("b"), fifo.poll());
            assertEquals(Optional.of("c"), fifo.poll());
            assertEquals(Optional.empty(), fifo.poll());
        });
        CHECKS.put("offerToAFullBufferReturnsFalseAndChangesNothing", factory -> {
            Fifo<String> fifo = factory.apply(2);
            assertTrue(fifo.offer("a"));
            assertTrue(fifo.offer("b"));
            assertFalse(fifo.offer("c"));
            assertEquals(2, fifo.size());
            assertEquals(Optional.of("a"), fifo.poll());
            assertEquals(Optional.of("b"), fifo.poll());
        });
        CHECKS.put("sizeStaysWithinZeroAndCapacity", factory -> {
            Fifo<String> fifo = factory.apply(2);
            assertEquals(0, fifo.size());
            fifo.offer("a");
            fifo.offer("b");
            fifo.offer("c");
            assertEquals(2, fifo.size());
            assertEquals(2, fifo.capacity());
            fifo.poll();
            fifo.poll();
            fifo.poll();
            assertEquals(0, fifo.size());
            assertEquals(2, fifo.capacity());
        });
        CHECKS.put("nullIsRejectedWithoutChangingState", factory -> {
            Fifo<String> fifo = factory.apply(2);
            fifo.offer("a");
            assertThrows(NullPointerException.class, () -> fifo.offer(null));
            assertEquals(1, fifo.size());
            assertEquals(Optional.of("a"), fifo.poll());
        });
        CHECKS.put("offersAreValidAfterPollsAndOrderSurvivesWrapAround", factory -> {
            Fifo<String> fifo = factory.apply(3);
            fifo.offer("a");
            fifo.offer("b");
            fifo.offer("c");
            assertEquals(Optional.of("a"), fifo.poll());
            assertTrue(fifo.offer("d"));
            assertEquals(Optional.of("b"), fifo.poll());
            assertEquals(Optional.of("c"), fifo.poll());
            assertEquals(Optional.of("d"), fifo.poll());
        });
    }

    /** Names of the checks that fail for this implementation. */
    static java.util.List<String> failures(IntFunction<Fifo<String>> factory) {
        java.util.List<String> failed = new java.util.ArrayList<>();
        CHECKS.forEach((name, check) -> {
            try {
                check.accept(factory);
            } catch (AssertionError | RuntimeException broken) {
                failed.add(name);
            }
        });
        return failed;
    }
}
