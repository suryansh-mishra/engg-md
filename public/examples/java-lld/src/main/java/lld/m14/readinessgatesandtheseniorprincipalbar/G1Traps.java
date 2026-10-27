package lld.m14.readinessgatesandtheseniorprincipalbar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;

/**
 * Gate G1's twelve trap questions as runnable methods. Each method performs the experiment the
 * question describes and returns what actually happens, so the answer key in the lesson is
 * checked by a test rather than asserted from memory. A learner takes the lesson's question text
 * first, predicts, and only then looks at the answer.
 */
public final class G1Traps {

    private G1Traps() {}

    private record WithArray(int[] values) {}

    /** Q1. A list is added to a HashSet and then changed. Is it still found, and how many entries? */
    public static String q01MutatedKey() {
        Set<List<Integer>> set = new HashSet<>();
        List<Integer> key = new ArrayList<>(List.of(1));
        set.add(key);
        key.add(2);
        return "contains=" + set.contains(key) + ",size=" + set.size();
    }

    /** Q2. Are the runtime classes of an ArrayList of String and an ArrayList of Integer the same? */
    public static boolean q02Erasure() {
        return new ArrayList<String>().getClass() == new ArrayList<Integer>().getClass();
    }

    /** Q3. After {@code b[0] = 9} where {@code b = a}, what is {@code a[0]}? */
    public static int q03Aliasing() {
        int[] a = {1, 2};
        int[] b = a;
        b[0] = 9;
        return a[0];
    }

    /** Q4. A PriorityQueue holds 5, 1, 4. What does repeated poll() return? (Iteration order is unspecified.) */
    public static List<Integer> q04PriorityQueuePollOrder() {
        PriorityQueue<Integer> pq = new PriorityQueue<>(List.of(5, 1, 4));
        List<Integer> out = new ArrayList<>();
        while (!pq.isEmpty()) {
            out.add(pq.poll());
        }
        return out;
    }

    /** Q5. A TreeSet compares ignoring case, a HashSet uses equals. Add "A" and "a" to each. Sizes? */
    public static String q05ComparatorVersusEquals() {
        Set<String> tree = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> hash = new HashSet<>();
        for (String s : List.of("A", "a")) {
            tree.add(s);
            hash.add(s);
        }
        return "tree=" + tree.size() + ",hash=" + hash.size();
    }

    /** Q6. Two Integers autoboxed from 127: is {@code ==} true? (The API guarantees this only for -128..127.) */
    public static boolean q06IntegerCacheGuaranteedRange() {
        Integer a = 127;
        Integer b = 127;
        return a == b;
    }

    /** Q7. {@code list.remove(1)} on [10, 20, 30]: what remains? And {@code remove(Integer.valueOf(10))} afterwards? */
    public static String q07RemoveOverload() {
        List<Integer> list = new ArrayList<>(List.of(10, 20, 30));
        list.remove(1);
        String afterIndex = list.toString();
        list.remove(Integer.valueOf(10));
        return afterIndex + " then " + list;
    }

    /** Q8. Is {@code 0.1 + 0.2 == 0.3}? */
    public static boolean q08FloatingPoint() {
        return 0.1 + 0.2 == 0.3;
    }

    /** Q9. A method does {@code try { return 1; } finally { return 2; }}. What does the caller get? */
    @SuppressWarnings("finally")
    public static int q09FinallyReturn() {
        try {
            return 1;
        } finally {
            return 2;
        }
    }

    /** Q10. What is {@code Math.abs(Integer.MIN_VALUE)}? */
    public static int q10AbsOfMinValue() {
        return Math.abs(Integer.MIN_VALUE);
    }

    /** Q11. A record holds an int[]. Are two records over arrays with equal contents equal? */
    public static boolean q11RecordWithArray() {
        int[] one = {1, 2};
        return new WithArray(one).equals(new WithArray(one.clone()));
    }

    /** Q12. After the base list grows, how big are an unmodifiable view and a List.copyOf snapshot? */
    public static String q12ViewVersusSnapshot() {
        List<Integer> base = new ArrayList<>(List.of(1));
        List<Integer> view = Collections.unmodifiableList(base);
        List<Integer> snapshot = List.copyOf(base);
        base.add(2);
        return "view=" + view.size() + ",snapshot=" + snapshot.size();
    }
}
