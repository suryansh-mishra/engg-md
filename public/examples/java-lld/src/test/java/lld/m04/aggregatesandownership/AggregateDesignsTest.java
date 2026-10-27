package lld.m04.aggregatesandownership;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import lld.m04.aggregatesandownership.VersionedStore.StaleVersionException;
import org.junit.jupiter.api.Test;

class AggregateDesignsTest {

    private static final SeminarId JAVA = new SeminarId("java");
    private static final SeminarId SQL = new SeminarId("sql");
    private static final SeminarId GO = new SeminarId("go");
    private static final StudentId ASHA = new StudentId("asha");
    private static final StudentId BEN = new StudentId("ben");
    private static final StudentId CHI = new StudentId("chi");

    private final VersionedStore<StudentId, Student> students = new VersionedStore<>(Student::copy);
    private final VersionedStore<SeminarId, Seminar> seminars = new VersionedStore<>(Seminar::copy);

    private void seed() {
        for (StudentId s : new StudentId[] {ASHA, BEN, CHI}) {
            students.create(s, new Student(s));
        }
        seminars.create(JAVA, new Seminar(JAVA, 1));
        seminars.create(SQL, new Seminar(SQL, 5));
        seminars.create(GO, new Seminar(GO, 5));
    }

    @Test
    void designA_eachRootEnforcesItsOwnInvariant() {
        seed();
        EnrollmentService service = new EnrollmentService(students, seminars);
        service.enroll(ASHA, JAVA);

        assertThrows(Seminar.SeminarFullException.class, () -> service.enroll(BEN, JAVA));
        assertTrue(students.load(BEN).value().seminars().isEmpty(), "failed enrollment leaves the student untouched");

        service.enroll(ASHA, SQL);
        assertThrows(Student.LoadExceededException.class, () -> service.enroll(ASHA, GO));
        assertEquals(2, students.load(ASHA).value().seminars().size());
    }

    @Test
    void designA_unrelatedEnrollmentsDoNotConflict() {
        seed();
        var asha = students.load(ASHA);
        var ben = students.load(BEN);
        asha.value().join(SQL);
        ben.value().join(GO);

        students.save(ASHA, asha.value(), asha.version());
        students.save(BEN, ben.value(), ben.version());

        assertEquals(2, students.load(ASHA).version());
        assertEquals(2, students.load(BEN).version());
    }

    @Test
    void designA_lostRaceOnTheSeminarCompensatesTheStudentSide() {
        seed();
        EnrollmentService racing = new EnrollmentService(students, seminars, () -> {
            var current = seminars.load(SQL);
            current.value().admit(CHI);
            seminars.save(SQL, current.value(), current.version());
        });

        assertThrows(StaleVersionException.class, () -> racing.enroll(ASHA, SQL));

        assertTrue(students.load(ASHA).value().seminars().isEmpty(), "student side was compensated");
        assertTrue(seminars.load(SQL).value().enrolled().contains(CHI));
    }

    @Test
    void designB_enforcesBothRulesAtomicallyInOneObject() {
        Registrar registrar = new Registrar();
        registrar.openSeminar(JAVA, 1);
        registrar.openSeminar(SQL, 5);
        registrar.openSeminar(GO, 5);

        registrar.enroll(ASHA, JAVA);
        registrar.enroll(ASHA, SQL);
        assertThrows(Student.LoadExceededException.class, () -> registrar.enroll(ASHA, GO));
        assertThrows(Seminar.SeminarFullException.class, () -> registrar.enroll(BEN, JAVA));
        assertEquals(1, registrar.seated(JAVA));
    }

    @Test
    void designB_unrelatedEnrollmentsStillConflictBecauseOneObjectIsOneVersion() {
        VersionedStore<String, Registrar> store = new VersionedStore<>(Registrar::copy);
        Registrar initial = new Registrar();
        initial.openSeminar(SQL, 5);
        initial.openSeminar(GO, 5);
        store.create("all", initial);

        var first = store.load("all");
        var second = store.load("all");
        first.value().enroll(ASHA, SQL);
        second.value().enroll(BEN, GO);

        store.save("all", first.value(), first.version());
        assertThrows(StaleVersionException.class, () -> store.save("all", second.value(), second.version()));
    }

    @Test
    void storeReturnsCopiesSoCallersCannotMutateStoredState() {
        seed();
        students.load(ASHA).value().join(SQL);
        assertTrue(students.load(ASHA).value().seminars().isEmpty());
    }
}
