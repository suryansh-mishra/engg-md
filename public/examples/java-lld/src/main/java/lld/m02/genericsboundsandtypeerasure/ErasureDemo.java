package lld.m02.genericsboundsandtypeerasure;

import java.util.ArrayList;
import java.util.List;

/**
 * Consequences of type erasure, kept local and deterministic. The raw-type code is
 * deliberate and suppressed; it is the failure being demonstrated.
 */
public final class ErasureDemo {

    private ErasureDemo() {}

    /** At run time both lists are plain {@code ArrayList}; the type arguments are gone. */
    public static boolean sameRuntimeClass() {
        List<String> strings = new ArrayList<>();
        List<Integer> integers = new ArrayList<>();
        return strings.getClass() == integers.getClass();
    }

    /**
     * BROKEN ON PURPOSE (heap pollution): a raw reference lets an Integer into a
     * {@code List<String>}. Nothing fails here; the cast is inserted where the value is read.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static List<String> pollutedList() {
        List<String> strings = new ArrayList<>();
        List raw = strings;
        raw.add(Integer.valueOf(42));
        return strings;
    }

    /** The compiler-inserted cast to String fails here, far from the bad insertion. */
    public static String firstElement(List<String> strings) {
        return strings.get(0);
    }
}
