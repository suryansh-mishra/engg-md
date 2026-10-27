package lld.m04.aggregatesandownership;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Aggregate root for one student's load. It enforces: at most {@link #MAX_SEMINARS} seminars,
 * no duplicates. It cannot see seminar capacity; that rule belongs to {@link Seminar}.
 *
 * <p>Thread safety: not thread-safe; see {@link Seminar}.
 */
public final class Student {

    public static final int MAX_SEMINARS = 2;

    public static final class LoadExceededException extends IllegalStateException {
        public LoadExceededException(StudentId id) {
            super("student " + id.value() + " already has " + MAX_SEMINARS + " seminars");
        }
    }

    private final StudentId id;
    private final Set<SeminarId> seminars = new LinkedHashSet<>();

    public Student(StudentId id) {
        this.id = Objects.requireNonNull(id, "id");
    }

    public StudentId id() {
        return id;
    }

    public Set<SeminarId> seminars() {
        return Collections.unmodifiableSet(seminars);
    }

    public void join(SeminarId seminar) {
        Objects.requireNonNull(seminar, "seminar");
        if (seminars.contains(seminar)) {
            throw new IllegalStateException(id.value() + " already joined " + seminar.value());
        }
        if (seminars.size() == MAX_SEMINARS) {
            throw new LoadExceededException(id);
        }
        seminars.add(seminar);
    }

    public void leave(SeminarId seminar) {
        seminars.remove(Objects.requireNonNull(seminar, "seminar"));
    }

    public Student copy() {
        Student copy = new Student(id);
        copy.seminars.addAll(seminars);
        return copy;
    }
}
