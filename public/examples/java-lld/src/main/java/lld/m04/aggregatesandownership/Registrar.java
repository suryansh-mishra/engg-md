package lld.m04.aggregatesandownership;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Design B: one aggregate that owns every seminar and every enrollment.
 *
 * <p>Both invariants hold atomically inside {@link #enroll}, because one object sees all the
 * data. The price is that the whole registrar is one consistency and versioning unit, so
 * unrelated enrollments conflict. Not thread-safe; see {@link VersionedStore}.
 */
public final class Registrar {

    private final Map<SeminarId, Integer> capacities = new HashMap<>();
    private final Map<SeminarId, Set<StudentId>> bySeminar = new HashMap<>();
    private final Map<StudentId, Set<SeminarId>> byStudent = new HashMap<>();

    public void openSeminar(SeminarId id, int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive: " + capacity);
        }
        capacities.put(Objects.requireNonNull(id, "id"), capacity);
        bySeminar.put(id, new LinkedHashSet<>());
    }

    public void enroll(StudentId student, SeminarId seminar) {
        Integer capacity = capacities.get(seminar);
        if (capacity == null) {
            throw new IllegalArgumentException("unknown seminar " + seminar.value());
        }
        Set<StudentId> seated = bySeminar.get(seminar);
        Set<SeminarId> load = byStudent.computeIfAbsent(student, s -> new LinkedHashSet<>());
        if (seated.contains(student)) {
            throw new IllegalStateException(student.value() + " already enrolled");
        }
        if (seated.size() == capacity) {
            throw new Seminar.SeminarFullException(seminar);
        }
        if (load.size() == Student.MAX_SEMINARS) {
            throw new Student.LoadExceededException(student);
        }
        seated.add(student);
        load.add(seminar);
    }

    public int seated(SeminarId seminar) {
        return bySeminar.get(seminar).size();
    }

    public Registrar copy() {
        Registrar copy = new Registrar();
        copy.capacities.putAll(capacities);
        bySeminar.forEach((k, v) -> copy.bySeminar.put(k, new LinkedHashSet<>(v)));
        byStudent.forEach((k, v) -> copy.byStudent.put(k, new HashSet<>(v)));
        return copy;
    }
}
