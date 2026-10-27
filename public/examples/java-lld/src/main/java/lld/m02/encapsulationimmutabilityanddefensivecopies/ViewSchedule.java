package lld.m02.encapsulationimmutabilityanddefensivecopies;

import java.util.Collections;
import java.util.List;

/**
 * BROKEN ON PURPOSE: wraps the caller's list in an unmodifiable <em>view</em> instead of
 * copying it. Nobody can modify the list through this object, but whoever owns the original
 * list still can, and the change shows through. Not thread-safe.
 */
public final class ViewSchedule {

    private final List<Integer> startMinutes;

    public ViewSchedule(List<Integer> startMinutes) {
        this.startMinutes = Collections.unmodifiableList(startMinutes);
    }

    public List<Integer> startMinutes() {
        return startMinutes;
    }
}
