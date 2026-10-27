package lld.m03.collectioncontractsandunmodifiableviews;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class CollectionContractsAndUnmodifiableViewsTest {

    @Test
    void snapshotIsIndependentButAViewShowsLaterChanges() {
        List<String> source = new ArrayList<>(List.of("a", "b"));
        List<String> snapshot = CollectionFacts.snapshot(source);
        List<String> view = CollectionFacts.readOnlyView(source);

        source.add("c");

        assertEquals(List.of("a", "b"), snapshot);
        assertEquals(List.of("a", "b", "c"), view);
        assertThrows(UnsupportedOperationException.class, () -> view.add("x"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add("x"));
    }

    @Test
    void immutableFactoriesRejectNullsAndFixedSizeListWritesThrough() {
        assertThrows(NullPointerException.class, () -> List.of("a", null));
        assertThrows(NullPointerException.class, () -> List.copyOf(java.util.Arrays.asList("a", null)));

        String[] array = {"a", "b"};
        List<String> fixed = CollectionFacts.fixedSizeOver(array);
        fixed.set(0, "z");

        assertEquals("z", array[0]);
        assertThrows(UnsupportedOperationException.class, () -> fixed.add("c"));
    }

    @Test
    void removeWithAnIntRemovesByPositionAndWithAnIntegerRemovesByValue() {
        List<Integer> numbers = List.of(10, 1, 2, 3);

        assertEquals(List.of(10, 2, 3), CollectionFacts.removeByPosition(numbers, 1));
        assertEquals(List.of(10, 2, 3), CollectionFacts.removeByValue(numbers, Integer.valueOf(1)));
        assertEquals(List.of(1, 2, 3), CollectionFacts.removeByValue(numbers, Integer.valueOf(10)));
    }

    @Test
    void sequencedMethodsGiveFirstLastAndAReversedView() {
        List<String> items = new ArrayList<>(List.of("a", "b", "c"));
        List<String> reversed = CollectionFacts.reversedView(items);

        assertEquals("a..c", CollectionFacts.firstAndLast(items));
        assertEquals(List.of("c", "b", "a"), reversed);
        items.add("d"); // the reversed list is a view too
        assertEquals("d", reversed.getFirst());
        assertThrows(NoSuchElementException.class, () -> new ArrayList<String>().getFirst());
    }

    // The next tests are the eight rows of the lesson's "choose a collection" table: each
    // states a requirement and asserts the contract that makes the chosen type the right one.

    @Test
    void requirement1_keepInsertionOrderWithDuplicates_list() {
        List<String> events = new ArrayList<>(List.of("open", "pay", "pay"));
        assertEquals(List.of("open", "pay", "pay"), events);
    }

    @Test
    void requirement2_rejectDuplicatesAndKeepInsertionOrder_linkedHashSet() {
        Set<String> seen = new LinkedHashSet<>();
        assertTrue(seen.add("b"));
        assertTrue(seen.add("a"));
        assertFalse(seen.add("b")); // add reports whether the set changed
        assertEquals(List.of("b", "a"), List.copyOf(seen));
    }

    @Test
    void requirement3_lookupByKey_hashMapReturnsThePreviousValueOnPut() {
        Map<String, Integer> stock = new HashMap<>();
        assertNull(stock.put("sku", 3));
        assertEquals(3, stock.put("sku", 5));
        assertNull(stock.get("missing")); // absent key reads as null, not an exception
    }

    @Test
    void requirement4_keysInSortedOrder_treeMap() {
        Map<String, Integer> sorted = new TreeMap<>(Map.of("b", 2, "c", 3, "a", 1));
        assertEquals(List.of("a", "b", "c"), List.copyOf(sorted.keySet()));
    }

    @Test
    void requirement5_lastInFirstOut_dequeNotTheLegacyStack() {
        Deque<Integer> stack = new ArrayDeque<>();
        stack.push(1);
        stack.push(2);
        assertEquals(2, stack.pop());
        assertEquals(1, stack.pop());
        assertThrows(NoSuchElementException.class, stack::pop);
    }

    @Test
    void requirement6_firstInFirstOut_queueMethodsDifferInHowTheyFail() {
        Deque<Integer> queue = new ArrayDeque<>();
        assertNull(queue.poll()); // poll reports empty with null
        assertThrows(NoSuchElementException.class, queue::remove); // remove reports with an exception
        queue.offer(1);
        assertEquals(1, queue.peek());
    }

    @Test
    void requirement7_orderedMapWithPredictableIteration_linkedHashMap() {
        Map<String, Integer> ordered = new LinkedHashMap<>();
        ordered.put("z", 1);
        ordered.put("a", 2);
        assertEquals(List.of("z", "a"), List.copyOf(ordered.keySet()));
    }

    @Test
    void requirement8_publishAFixedReferenceTable_immutableMapRejectsChange() {
        Map<String, Integer> table = Map.of("small", 1, "large", 3);
        assertEquals(3, table.get("large"));
        assertThrows(UnsupportedOperationException.class, () -> table.put("huge", 9));
    }
}
