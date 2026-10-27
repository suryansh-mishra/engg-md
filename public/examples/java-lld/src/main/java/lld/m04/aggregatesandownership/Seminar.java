package lld.m04.aggregatesandownership;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Aggregate root for one seminar's seats. It enforces: enrolled students never exceed capacity,
 * and a student appears at most once. It knows students only by {@link StudentId}.
 *
 * <p>Thread safety: not thread-safe. Concurrent writers are detected by the version check in
 * {@link VersionedStore}, not by locking here.
 */
public final class Seminar {

    public static final class SeminarFullException extends IllegalStateException {
        public SeminarFullException(SeminarId id) {
            super("seminar " + id.value() + " is full");
        }
    }

    private final SeminarId id;
    private final int capacity;
    private final Set<StudentId> enrolled = new LinkedHashSet<>();

    public Seminar(SeminarId id, int capacity) {
        this.id = Objects.requireNonNull(id, "id");
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        this.capacity = capacity;
    }

    public SeminarId id() {
        return id;
    }

    public Set<StudentId> enrolled() {
        return Collections.unmodifiableSet(enrolled);
    }

    public void admit(StudentId student) {
        Objects.requireNonNull(student, "student");
        if (enrolled.contains(student)) {
            throw new IllegalStateException(student.value() + " is already enrolled in " + id.value());
        }
        if (enrolled.size() == capacity) {
            throw new SeminarFullException(id);
        }
        enrolled.add(student);
    }

    public void release(StudentId student) {
        enrolled.remove(Objects.requireNonNull(student, "student"));
    }

    public Seminar copy() {
        Seminar copy = new Seminar(id, capacity);
        copy.enrolled.addAll(enrolled);
        return copy;
    }
}
