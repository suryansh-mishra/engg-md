package lld.m03.collectioncontractsandunmodifiableviews;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Executable contrasts between a snapshot, a view and a fixed-size wrapper. Stateless
 * helpers; the lists passed in are mutated only where a method says so.
 */
public final class CollectionFacts {

    private CollectionFacts() {}

    /** An independent, unmodifiable copy. Later changes to {@code source} do not show through. */
    public static List<String> snapshot(List<String> source) {
        return List.copyOf(source);
    }

    /** An unmodifiable <em>view</em>: callers cannot modify it, but changes to {@code source} do show. */
    public static List<String> readOnlyView(List<String> source) {
        return Collections.unmodifiableList(source);
    }

    /** Fixed-size list over an array: {@code set} writes through to the array; {@code add} fails. */
    public static List<String> fixedSizeOver(String[] array) {
        return java.util.Arrays.asList(array);
    }

    /** The overload trap: {@code remove(int)} removes by position, {@code remove(Object)} by equality. */
    public static List<Integer> removeByPosition(List<Integer> numbers, int index) {
        List<Integer> copy = new ArrayList<>(numbers);
        copy.remove(index);
        return copy;
    }

    public static List<Integer> removeByValue(List<Integer> numbers, Integer value) {
        List<Integer> copy = new ArrayList<>(numbers);
        copy.remove(value);
        return copy;
    }

    /** Java 21 sequenced collections: first, last and a reversed view on every {@code List}. */
    public static String firstAndLast(List<String> items) {
        return items.getFirst() + ".." + items.getLast();
    }

    public static List<String> reversedView(List<String> items) {
        return items.reversed();
    }
}
