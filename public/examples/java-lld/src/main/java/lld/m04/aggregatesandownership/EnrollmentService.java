package lld.m04.aggregatesandownership;

import java.util.Objects;

/**
 * Design A: two small aggregates, coordinated by an application service.
 *
 * <p>Each aggregate enforces its own invariant atomically. The rule that spans them ("an
 * enrollment appears on both sides") is eventually consistent: if the second save loses a race,
 * the service compensates the first. The compensation can itself fail; this class does not hide
 * that, it lets the exception propagate.
 */
public final class EnrollmentService {

    private final VersionedStore<StudentId, Student> students;
    private final VersionedStore<SeminarId, Seminar> seminars;
    private final Runnable betweenLoadAndSave;

    public EnrollmentService(VersionedStore<StudentId, Student> students,
                             VersionedStore<SeminarId, Seminar> seminars) {
        this(students, seminars, () -> { });
    }

    /** The hook is a test seam that runs after both aggregates are loaded and before any is saved. */
    public EnrollmentService(VersionedStore<StudentId, Student> students,
                             VersionedStore<SeminarId, Seminar> seminars,
                             Runnable betweenLoadAndSave) {
        this.students = Objects.requireNonNull(students, "students");
        this.seminars = Objects.requireNonNull(seminars, "seminars");
        this.betweenLoadAndSave = Objects.requireNonNull(betweenLoadAndSave, "betweenLoadAndSave");
    }

    public void enroll(StudentId studentId, SeminarId seminarId) {
        var student = students.load(studentId);
        var seminar = seminars.load(seminarId);
        betweenLoadAndSave.run();

        student.value().join(seminarId);
        seminar.value().admit(studentId);

        students.save(studentId, student.value(), student.version());
        try {
            seminars.save(seminarId, seminar.value(), seminar.version());
        } catch (VersionedStore.StaleVersionException lost) {
            var current = students.load(studentId);
            current.value().leave(seminarId);
            students.save(studentId, current.value(), current.version());
            throw lost;
        }
    }
}
