package lld.m02.lambdasfunctionalinterfacesandstreams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LambdasFunctionalInterfacesAndStreamsTest {

    @Test
    void lambdaImplementsTheSingleAbstractMethodAndDiscountsCompose() {
        Discount tenOff = Discount.percentOff(10);
        Discount flatTwoHundred = price -> price - 200;

        assertEquals(900, tenOff.apply(1000));
        assertEquals(700, tenOff.then(flatTwoHundred).apply(1000));
        assertEquals(1000, Discount.none().apply(1000));
        assertThrows(IllegalArgumentException.class, () -> Discount.percentOff(101));
    }

    @Test
    void lambdaCapturesAnEffectivelyFinalVariable() {
        int percent = 25;
        Discount captured = price -> price - price * percent / 100;

        assertEquals(750, captured.apply(1000));
    }

    @Test
    void intermediateOperationsDoNothingWithoutATerminalOperation() {
        assertEquals(List.of(), StreamFacts.traceWithoutTerminalOperation(List.of(1, 2, 3, 4)));
    }

    @Test
    void elementsFlowOneAtATimeThroughTheWholePipeline() {
        assertEquals(
                List.of("filter 1", "filter 2", "map 2", "filter 3", "filter 4", "map 4"),
                StreamFacts.traceWithTerminalOperation(List.of(1, 2, 3, 4)));
    }

    @Test
    void findFirstStopsAfterTheFirstMatch() {
        assertEquals(3, StreamFacts.elementsExaminedByFindFirst(List.of(1, 2, 9, 4, 5, 6), 5));
    }

    @Test
    void aStreamCannotBeConsumedTwice() {
        assertThrows(IllegalStateException.class, () -> StreamFacts.consumeTwice(List.of(1, 2)));
    }

    @Test
    void pureTransformationReturnsANewListAndLeavesTheSourceAlone() {
        List<Integer> source = new ArrayList<>(List.of(1, 2, 3, 4));

        List<Integer> result = StreamFacts.evensTimesTen(source);

        assertEquals(List.of(20, 40), result);
        assertEquals(List.of(1, 2, 3, 4), source);
    }

    @Test
    void exceptionsInsideLambdasSurfaceFromTheTerminalOperation() {
        assertEquals(List.of(1, 2), StreamFacts.parseAll(List.of("1", "2")));
        assertThrows(NumberFormatException.class, () -> StreamFacts.parseAll(List.of("1", "x")));
    }

    @Test
    void checkedExceptionsMustBeWrappedAtTheLambdaBoundary() {
        StreamFacts.IoLoader loader = name -> {
            if (name.equals("bad")) {
                throw new IOException("disk");
            }
            return name.toUpperCase();
        };

        assertEquals(List.of("A", "B"), StreamFacts.loadAll(List.of("a", "b"), loader));
        UncheckedIOException failure =
                assertThrows(UncheckedIOException.class, () -> StreamFacts.loadAll(List.of("a", "bad"), loader));
        assertEquals("disk", failure.getCause().getMessage());
    }

    @Test
    void parallelSumMatchesTheSequentialLoopBecauseAdditionIsAssociative() {
        List<Integer> numbers = new ArrayList<>();
        long expected = 0;
        for (int i = 1; i <= 10_000; i++) {
            numbers.add(i);
            expected += i;
        }

        assertEquals(expected, StreamFacts.parallelSum(numbers));
    }
}
