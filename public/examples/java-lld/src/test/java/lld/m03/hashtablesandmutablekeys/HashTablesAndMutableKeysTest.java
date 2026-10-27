package lld.m03.hashtablesandmutablekeys;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HashTablesAndMutableKeysTest {

    /** Equality and hash both depend on the mutable {@code name}: a key that can move. */
    private static final class Tag {
        private String name;

        Tag(String name) {
            this.name = name;
        }

        void rename(String newName) {
            name = newName;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Tag that && name.equals(that.name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }
    }

    /** Every instance lands in one bucket; equals still separates them. */
    private record Colliding(int id) {
        @Override
        public int hashCode() {
            return 42;
        }
    }

    @Test
    void putReturnsThePreviousValueAndGetAndRemoveWork() {
        MiniHashTable<String, Integer> table = new MiniHashTable<>();

        assertNull(table.put("a", 1));
        assertEquals(1, table.put("a", 2));
        assertEquals(2, table.get("a"));
        assertEquals(1, table.size());
        assertEquals(2, table.remove("a"));
        assertNull(table.get("a"));
        assertEquals(0, table.size());
        assertThrows(NullPointerException.class, () -> table.put(null, 1));
    }

    @Test
    void collidingKeysShareABucketAndEqualsStillSeparatesThem() {
        MiniHashTable<Colliding, String> table = new MiniHashTable<>();
        for (int i = 0; i < 5; i++) {
            table.put(new Colliding(i), "v" + i);
        }

        assertEquals(5, table.size());
        assertEquals(5, table.longestChain()); // one bucket holds all five
        assertEquals("v3", table.get(new Colliding(3)));
        assertEquals("v4", table.remove(new Colliding(4)));
        assertEquals(4, table.longestChain());
    }

    @Test
    void tableDoublesWhenLoadFactorIsExceededAndKeepsEveryEntry() {
        MiniHashTable<Integer, Integer> table = new MiniHashTable<>();
        assertEquals(16, table.bucketCount());

        for (int i = 0; i < 12; i++) {
            table.put(i, i * i);
        }
        assertEquals(16, table.bucketCount()); // 12 = 0.75 * 16 does not yet exceed the threshold

        table.put(12, 144);
        assertEquals(32, table.bucketCount());
        for (int i = 0; i <= 12; i++) {
            assertEquals(i * i, table.get(i));
        }
    }

    @Test
    void totalResizeWorkStaysBelowTwoMovesPerInsertion() {
        MiniHashTable<Integer, Integer> table = new MiniHashTable<>();
        int n = 10_000;

        for (int i = 0; i < n; i++) {
            table.put(i, i);
        }

        // Doubling makes resize sizes 12, 24, 48, ... so the total moves form a geometric sum
        // below 2n: amortized O(1) per insertion even though one insertion can move many nodes.
        assertTrue(table.rehashMoves() < 2L * n, "moves=" + table.rehashMoves());
        assertEquals(n, table.size());
    }

    @Test
    void mutatingAKeyAfterInsertionLosesItInOurTableAndInHashMap() {
        MiniHashTable<Tag, String> table = new MiniHashTable<>();
        Map<Tag, String> jdk = new HashMap<>();
        Tag key = new Tag("draft");
        table.put(key, "value");
        jdk.put(key, "value");

        key.rename("final");

        assertNull(table.get(key));
        assertNull(jdk.get(key));
        assertFalse(table.containsKey(key));
        assertEquals(1, table.size()); // the entry is still there, just unreachable
        assertEquals(1, jdk.size());
        assertNull(jdk.get(new Tag("draft"))); // an equal-to-the-old-state key finds the bucket, but equals fails
    }

    @Test
    void restoringTheOldStateMakesTheEntryReachableAgain() {
        Map<Tag, String> jdk = new HashMap<>();
        Tag key = new Tag("draft");
        jdk.put(key, "value");
        key.rename("final");

        key.rename("draft");

        assertEquals("value", jdk.get(key));
    }
}
