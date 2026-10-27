package lld.m01.counter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

/** Eight behaviors of {@link Counter}; two of the eight methods are parameterized. */
class CounterTest {

    @Test
    void newCounterStartsAtItsInitialValue() {
        Counter counter = new Counter(3, 10);

        assertEquals(3, counter.value());
    }

    @Test
    void incrementAddsOne() {
        Counter counter = new Counter(0, 10);

        counter.increment();
        counter.increment();

        assertEquals(2, counter.value());
    }

    @ParameterizedTest(name = "start {0} + delta {1} = {2}")
    @CsvSource({
        "0, 5, 5",
        "5, -5, 0",
        "4, 0, 4",
        "7, 3, 10",
    })
    void addAppliesPositiveZeroAndNegativeDeltas(int start, int delta, int expected) {
        Counter counter = new Counter(start, 10);

        counter.add(delta);

        assertEquals(expected, counter.value());
    }

    @Test
    void decrementBelowZeroIsRejected() {
        Counter counter = new Counter(0, 10);

        IllegalStateException failure = assertThrows(IllegalStateException.class, counter::decrement);

        assertEquals("value 0 + -1 is outside [0, 10]", failure.getMessage());
    }

    @Test
    void rejectedChangesLeaveTheValueUnchanged() {
        Counter counter = new Counter(10, 10);

        assertThrows(IllegalStateException.class, counter::increment);
        assertEquals(10, counter.value());

        // 1 + Integer.MAX_VALUE overflows int; it must be rejected, not wrap to a negative value.
        Counter large = new Counter(1, Integer.MAX_VALUE);
        assertThrows(IllegalStateException.class, () -> large.add(Integer.MAX_VALUE));
        assertEquals(1, large.value());
    }

    @Test
    void resetReturnsToTheInitialValueNotToZero() {
        Counter counter = new Counter(4, 10);
        counter.add(5);

        counter.reset();

        assertEquals(4, counter.value());
    }

    @ParameterizedTest(name = "initial {0}, limit {1} is invalid")
    @CsvSource({
        "0, 0",
        "0, -1",
        "-1, 5",
        "6, 5",
    })
    void constructorRejectsInvalidArguments(int initial, int limit) {
        assertThrows(IllegalArgumentException.class, () -> new Counter(initial, limit));
    }

    @Test
    void separateCountersDoNotShareState() {
        Counter first = new Counter(0, 10);
        Counter second = new Counter(0, 10);

        first.increment();

        assertEquals(1, first.value());
        assertEquals(0, second.value());
    }
}
