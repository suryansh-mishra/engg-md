package lld.m03.orderingcomparatorsandsortedcollections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lld.m03.orderingcomparatorsandsortedcollections.Leaderboard.Entry;
import org.junit.jupiter.api.Test;

class OrderingComparatorsAndSortedCollectionsTest {

    private static final List<Entry> ENTRIES = List.of(
            new Entry("dana", 90, 500),
            new Entry("alex", 90, 500),
            new Entry("kim", 90, 100),
            new Entry("lee", 120, 900),
            new Entry("max", 10, 1));

    @Test
    void rankingBreaksTiesByEarlierTimeThenPlayerId() {
        List<String> ids = Leaderboard.rank(ENTRIES).stream().map(Entry::playerId).toList();
        assertEquals(List.of("lee", "kim", "alex", "dana", "max"), ids);
    }

    @Test
    void rankingIsIndependentOfInputOrder() {
        List<Entry> shuffled = new ArrayList<>(ENTRIES);
        Collections.reverse(shuffled);
        assertEquals(Leaderboard.rank(ENTRIES), Leaderboard.rank(shuffled));
    }

    @Test
    void treeSetWithATotalOrderKeepsEveryEntry() {
        Set<Entry> sorted = new TreeSet<>(Leaderboard.RANKING);
        sorted.addAll(ENTRIES);
        assertEquals(ENTRIES.size(), sorted.size());
    }

    @Test
    void aComparatorThatTreatsDistinctEntriesAsEqualMakesTreeSetDropThem() {
        Set<Entry> byScoreOnly = new TreeSet<>(java.util.Comparator.comparingInt(Entry::score));
        byScoreOnly.addAll(ENTRIES);

        assertEquals(3, byScoreOnly.size()); // dana, alex and kim share a score; only one survives
        assertEquals(3, Leaderboard.naiveByScore(ENTRIES).size());
    }

    @Test
    void bigDecimalIsEqualInATreeSetButNotInAHashSet() {
        BigDecimal one = new BigDecimal("1.0");
        BigDecimal oneAgain = new BigDecimal("1.00");

        assertFalse(one.equals(oneAgain)); // equals compares scale too
        assertEquals(0, one.compareTo(oneAgain)); // compareTo does not

        Set<BigDecimal> hashed = new HashSet<>(List.of(one, oneAgain));
        Set<BigDecimal> sorted = new TreeSet<>(List.of(one, oneAgain));
        assertEquals(2, hashed.size());
        assertEquals(1, sorted.size());
    }

    @Test
    void subtractionAsComparisonOverflowsButIntegerCompareDoesNot() {
        int big = Integer.MAX_VALUE;
        int negative = -10;

        assertTrue(big > negative);
        assertTrue(Leaderboard.brokenCompare(big, negative) < 0); // wraps around: wrong sign
        assertTrue(Leaderboard.safeCompare(big, negative) > 0);
    }
}
