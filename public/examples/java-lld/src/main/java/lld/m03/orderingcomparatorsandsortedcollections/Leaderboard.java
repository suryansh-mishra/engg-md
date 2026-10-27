package lld.m03.orderingcomparatorsandsortedcollections;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Leaderboard ranked by score (highest first), then by earlier achievement time, then by player
 * id. The final id comparison makes the order total, so no two distinct entries compare equal.
 */
public final class Leaderboard {

    public record Entry(String playerId, int score, long achievedAtMillis) {
        public Entry {
            Objects.requireNonNull(playerId, "playerId");
        }
    }

    public static final Comparator<Entry> RANKING = Comparator
            .comparingInt(Entry::score).reversed()
            .thenComparingLong(Entry::achievedAtMillis)
            .thenComparing(Entry::playerId);

    /** Naive ranking that treats equal scores as the same key: a TreeMap silently drops entries. */
    public static Map<Integer, String> naiveByScore(List<Entry> entries) {
        Map<Integer, String> byScore = new TreeMap<>(Comparator.reverseOrder());
        for (Entry e : entries) {
            byScore.put(e.score(), e.playerId());
        }
        return byScore;
    }

    public static List<Entry> rank(List<Entry> entries) {
        return entries.stream().sorted(RANKING).toList();
    }

    /** The classic overflow bug: subtraction as comparison. Kept only to be tested and rejected. */
    public static int brokenCompare(int a, int b) {
        return a - b;
    }

    public static int safeCompare(int a, int b) {
        return Integer.compare(a, b);
    }
}
