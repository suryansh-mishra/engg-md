package lld.m06.tabledrivenandstatemachinetests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;

class OrderStateMachineTest {

    /** The independent oracle: written by hand as a table, never derived from the implementation. */
    private static final Map<OrderState, Map<OrderEvent, OrderState>> LEGAL = new EnumMap<>(OrderState.class);

    static {
        LEGAL.put(OrderState.NEW, Map.of(OrderEvent.PAY, OrderState.PAID, OrderEvent.CANCEL, OrderState.CANCELLED));
        LEGAL.put(OrderState.PAID, Map.of(OrderEvent.SHIP, OrderState.SHIPPED, OrderEvent.CANCEL, OrderState.CANCELLED));
        LEGAL.put(OrderState.SHIPPED, Map.of(OrderEvent.DELIVER, OrderState.DELIVERED));
        LEGAL.put(OrderState.DELIVERED, Map.of());
        LEGAL.put(OrderState.CANCELLED, Map.of());
    }

    /** Every (state, event) cell where the rules disagree with the oracle, as readable strings. */
    static List<String> disagreements(TransitionRules rules) {
        List<String> diff = new ArrayList<>();
        for (OrderState state : OrderState.values()) {
            for (OrderEvent event : OrderEvent.values()) {
                Optional<OrderState> expected = Optional.ofNullable(LEGAL.get(state).get(event));
                Optional<OrderState> actual = rules.next(state, event);
                if (!expected.equals(actual)) {
                    diff.add(state + " x " + event + ": expected " + expected + " but was " + actual);
                }
            }
        }
        return diff;
    }

    static Stream<Object[]> everyCell() {
        List<Object[]> cells = new ArrayList<>();
        for (OrderState s : OrderState.values()) {
            for (OrderEvent e : OrderEvent.values()) {
                cells.add(new Object[] {s, e, LEGAL.get(s).get(e)});
            }
        }
        return cells.stream();
    }

    @Test
    void oracleCoversTheWholeMatrix() {
        assertEquals(OrderState.values().length, LEGAL.size());
        assertEquals(20, OrderState.values().length * OrderEvent.values().length);
    }

    @ParameterizedTest(name = "{0} x {1} -> {2}")
    @MethodSource("everyCell")
    void everyCellOfTheMatrixBehavesAsSpecified(OrderState from, OrderEvent event, OrderState expected) {
        Optional<OrderState> actual = new OrderRules().next(from, event);
        assertEquals(Optional.ofNullable(expected), actual);
        Order order = driveTo(from);
        if (expected == null) {
            assertThrows(IllegalStateException.class, () -> order.apply(event));
            assertEquals(from, order.state(), "illegal event leaves the state unchanged");
        } else {
            order.apply(event);
            assertEquals(expected, order.state());
        }
    }

    private static Order driveTo(OrderState target) {
        Order order = new Order(new OrderRules());
        List<OrderEvent> path = switch (target) {
            case NEW -> List.of();
            case PAID -> List.of(OrderEvent.PAY);
            case SHIPPED -> List.of(OrderEvent.PAY, OrderEvent.SHIP);
            case DELIVERED -> List.of(OrderEvent.PAY, OrderEvent.SHIP, OrderEvent.DELIVER);
            case CANCELLED -> List.of(OrderEvent.CANCEL);
        };
        path.forEach(order::apply);
        assertEquals(target, order.state());
        return order;
    }

    /** A plausible bug: cancelling after shipment. The matrix test pinpoints exactly one cell. */
    private static final class LooseRules implements TransitionRules {
        private final OrderRules strict = new OrderRules();

        @Override
        public Optional<OrderState> next(OrderState from, OrderEvent event) {
            if (from == OrderState.SHIPPED && event == OrderEvent.CANCEL) {
                return Optional.of(OrderState.CANCELLED);
            }
            return strict.next(from, event);
        }
    }

    @Test
    void theMatrixComparisonNamesTheSingleWrongCellOfAMutant() {
        assertTrue(disagreements(new OrderRules()).isEmpty());
        List<String> diff = disagreements(new LooseRules());
        assertEquals(1, diff.size(), diff::toString);
        assertTrue(diff.get(0).startsWith("SHIPPED x CANCEL"));
    }

    @Test
    void terminalStatesStayTerminalForEveryEvent() {
        for (OrderState terminal : List.of(OrderState.DELIVERED, OrderState.CANCELLED)) {
            for (OrderEvent event : OrderEvent.values()) {
                assertTrue(new OrderRules().next(terminal, event).isEmpty(), terminal + " x " + event);
            }
        }
    }

    @Test
    void sequencesOfLegalEventsReachTheDocumentedEndStates() {
        Order happy = new Order(new OrderRules());
        List.of(OrderEvent.PAY, OrderEvent.SHIP, OrderEvent.DELIVER).forEach(happy::apply);
        assertEquals(OrderState.DELIVERED, happy.state());
        Order cancelled = new Order(new OrderRules());
        cancelled.apply(OrderEvent.PAY);
        cancelled.apply(OrderEvent.CANCEL);
        assertThrows(IllegalStateException.class, () -> cancelled.apply(OrderEvent.SHIP));
        assertEquals(OrderState.CANCELLED, cancelled.state());
    }

    @ParameterizedTest(name = "{0} days -> {1}")
    @CsvSource({"0,true", "1,true", "29,true", "30,true", "31,false", "365,false", "2147483647,false"})
    void returnWindowBoundariesAndEquivalenceClasses(int days, boolean expected) {
        assertEquals(expected, ReturnWindow.allowed(days));
    }

    @ParameterizedTest
    @CsvSource({"-1", "-2147483648"})
    void negativeDaysAreAnInvalidClassNotAFalseAnswer(int days) {
        assertThrows(IllegalArgumentException.class, () -> ReturnWindow.allowed(days));
    }
}
