package lld.m02.encapsulationimmutabilityanddefensivecopies;

import java.util.List;

/**
 * An immutable, validated list of daily start times, in minutes after midnight.
 *
 * <p>Immutable: all fields are final, the list is a private copy that cannot be modified, and
 * no method hands out mutable internal state. Instances are safe to share between threads
 * because of that immutability (and, additionally, JLS 17.5 final-field semantics).
 */
public final class Schedule {

    public static final int MINUTES_PER_DAY = 24 * 60;

    private final List<Integer> startMinutes;

    private Schedule(List<Integer> startMinutes) {
        this.startMinutes = startMinutes;
    }

    /**
     * @throws NullPointerException if the list or any element is null
     * @throws IllegalArgumentException if any value is outside {@code [0, 1440)} or the values
     *     are not strictly increasing
     */
    public static Schedule of(List<Integer> startMinutes) {
        List<Integer> copy = List.copyOf(startMinutes); // snapshot; rejects null elements
        int previous = -1;
        for (int minute : copy) {
            if (minute < 0 || minute >= MINUTES_PER_DAY) {
                throw new IllegalArgumentException("minute out of range: " + minute);
            }
            if (minute <= previous) {
                throw new IllegalArgumentException("minutes must be strictly increasing: " + copy);
            }
            previous = minute;
        }
        return new Schedule(copy);
    }

    public List<Integer> startMinutes() {
        return startMinutes; // already unmodifiable and private to this object
    }

    public int size() {
        return startMinutes.size();
    }
}
