package lld.m02.genericsboundsandtypeerasure;

import java.util.ArrayList;
import java.util.List;

/** Generic helper methods showing bounds and the producer/consumer wildcard rule. Stateless. */
public final class GenericMethods {

    private GenericMethods() {}

    /**
     * Largest element. {@code T} must be comparable with itself or a supertype of itself, so
     * {@code java.sql.Timestamp}-style subclasses of a comparable base still qualify.
     */
    public static <T extends Comparable<? super T>> T max(List<? extends T> items) {
        if (items.isEmpty()) {
            throw new IllegalArgumentException("items must not be empty");
        }
        T best = items.get(0);
        for (T candidate : items) {
            if (candidate.compareTo(best) > 0) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * Producer extends, consumer super: {@code source} only produces values, {@code target}
     * only consumes them, so {@code List<Integer>} can be copied into {@code List<Number>}.
     */
    public static <T> void copy(List<? extends T> source, List<? super T> target) {
        for (T item : source) {
            target.add(item);
        }
    }

    /** Sum of the values as {@code double}; the wildcard list is read-only here. */
    public static double sum(List<? extends Number> numbers) {
        double total = 0;
        for (Number number : numbers) {
            total += number.doubleValue();
        }
        return total;
    }

    /** Creates a fresh list; generic arrays cannot be created, so lists are used instead. */
    public static <T> List<T> listOf(T first, T second) {
        List<T> list = new ArrayList<>();
        list.add(first);
        list.add(second);
        return list;
    }
}
