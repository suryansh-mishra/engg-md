package lld.m03.accessorderiterationandfailfastiterators;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;

class AccessOrderIterationAndFailFastIteratorsTest {

    @Test
    void leastRecentlyUsedEntryIsEvictedAndGetRefreshesRecency() {
        LruCache<String, Integer> cache = new LruCache<>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.get("a"); // a becomes most recent
        cache.put("c", 3); // evicts b

        assertEquals(List.of("a", "c"), List.copyOf(cache.keySet()));
        assertNull(cache.get("b"));
    }

    @Test
    void overwritingAnExistingKeyDoesNotEvict() {
        LruCache<String, Integer> cache = new LruCache<>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("a", 10);

        assertEquals(2, cache.size());
        assertEquals(List.of("b", "a"), List.copyOf(cache.keySet()));
    }

    @Test
    void capacityMustBePositive() {
        assertThrows(IllegalArgumentException.class, () -> new LruCache<String, String>(0));
    }

    @Test
    void getDuringIterationOfAnAccessOrderMapThrows() {
        LruCache<String, Integer> cache = new LruCache<>(3);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("c", 3);

        assertThrows(ConcurrentModificationException.class, () -> {
            for (String key : cache.keySet()) {
                cache.get(key); // a read is a structural modification in access order
            }
        });
    }

    @Test
    void removingDuringForEachThrowsOnTheNextStep() {
        List<Integer> numbers = new ArrayList<>(List.of(1, 2, 3, 4));

        assertThrows(ConcurrentModificationException.class, () -> {
            for (Integer n : numbers) {
                if (n == 1) {
                    numbers.remove(n);
                }
            }
        });
    }

    @Test
    void removingTheSecondToLastElementSilentlySkipsTheCheck() {
        // Implementation quirk of ArrayList on JDK 21, not a guarantee: hasNext() sees
        // cursor == size and stops before next() can detect the change.
        List<Integer> numbers = new ArrayList<>(List.of(1, 2, 3));
        List<Integer> visited = new ArrayList<>();

        for (Integer n : numbers) {
            visited.add(n);
            if (n == 2) {
                numbers.remove(n);
            }
        }

        assertEquals(List.of(1, 2), visited);
    }

    @Test
    void iteratorRemoveAndRemoveIfAreTheSafeWays() {
        List<Integer> viaIterator = new ArrayList<>(List.of(1, 2, 3, 4));
        for (Iterator<Integer> it = viaIterator.iterator(); it.hasNext(); ) {
            if (it.next() % 2 == 0) {
                it.remove();
            }
        }
        List<Integer> viaPredicate = new ArrayList<>(List.of(1, 2, 3, 4));
        viaPredicate.removeIf(n -> n % 2 == 0);

        assertEquals(List.of(1, 3), viaIterator);
        assertEquals(List.of(1, 3), viaPredicate);
    }
}
