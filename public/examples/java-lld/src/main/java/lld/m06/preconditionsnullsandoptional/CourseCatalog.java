package lld.m06.preconditionsnullsandoptional;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Course seats with explicit preconditions. Thread safety: methods are synchronized on this instance.
 *
 * <p>Validation policy, one row per rule (the lesson's table mirrors this):
 * null argument -> {@link NullPointerException} naming the parameter; malformed value ->
 * {@link IllegalArgumentException}; legal value at the wrong moment -> {@link IllegalStateException}.
 */
public final class CourseCatalog {

    private final Map<String, Integer> remaining = new HashMap<>();
    private final Map<String, Boolean> open = new HashMap<>();

    public CourseCatalog(Map<String, Integer> capacities) {
        Objects.requireNonNull(capacities, "capacities");
        // Copy first, validate the copy: later changes by the caller cannot invalidate our checks.
        Map<String, Integer> copy = new HashMap<>(capacities);
        for (Map.Entry<String, Integer> e : copy.entrySet()) {
            String id = requireText(e.getKey(), "courseId");
            Integer capacity = Objects.requireNonNull(e.getValue(), "capacity for " + id);
            if (capacity < 0) {
                throw new IllegalArgumentException("capacity for " + id + " must be >= 0 but was " + capacity);
            }
            remaining.put(id, capacity);
            open.put(id, Boolean.TRUE);
        }
    }

    /** Absence is a normal answer here, so the return type says so. Never returns null. */
    public synchronized Optional<Integer> remaining(String courseId) {
        requireText(courseId, "courseId");
        return Optional.ofNullable(remaining.get(courseId));
    }

    /** Returns seats left after the enrolment. */
    public synchronized int enroll(String courseId, String studentId, int seats) {
        requireText(courseId, "courseId");
        requireText(studentId, "studentId");
        if (seats <= 0) {
            throw new IllegalArgumentException("seats must be > 0 but was " + seats);
        }
        Integer left = remaining.get(courseId);
        if (left == null) {
            throw new IllegalArgumentException("unknown course: " + courseId);
        }
        if (!open.get(courseId)) {
            throw new IllegalStateException("course " + courseId + " is closed");
        }
        if (seats > left) {
            throw new IllegalStateException("course " + courseId + " has " + left + " seats, requested " + seats);
        }
        remaining.put(courseId, left - seats);
        return left - seats;
    }

    public synchronized void close(String courseId) {
        requireText(courseId, "courseId");
        if (!remaining.containsKey(courseId)) {
            throw new IllegalArgumentException("unknown course: " + courseId);
        }
        open.put(courseId, Boolean.FALSE);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
