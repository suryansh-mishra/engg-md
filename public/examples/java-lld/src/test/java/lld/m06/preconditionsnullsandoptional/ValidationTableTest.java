package lld.m06.preconditionsnullsandoptional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ValidationTableTest {

    private record Row(String name, Runnable call, Class<? extends RuntimeException> expected, String messagePart) {
    }

    private static CourseCatalog catalog() {
        return new CourseCatalog(Map.of("java", 3, "sql", 0));
    }

    static Stream<Arguments> rows() {
        CourseCatalog c = catalog();
        c.close("sql");
        return Stream.of(
                row("null courseId", () -> catalog().enroll(null, "ada", 1), NullPointerException.class, "courseId"),
                row("blank studentId", () -> catalog().enroll("java", " ", 1), IllegalArgumentException.class, "studentId"),
                row("zero seats", () -> catalog().enroll("java", "ada", 0), IllegalArgumentException.class, "seats must be > 0"),
                row("negative seats", () -> catalog().enroll("java", "ada", -2), IllegalArgumentException.class, "-2"),
                row("unknown course", () -> catalog().enroll("rust", "ada", 1), IllegalArgumentException.class, "unknown course"),
                row("closed course", () -> c.enroll("sql", "ada", 1), IllegalStateException.class, "closed"),
                row("more seats than left", () -> catalog().enroll("java", "ada", 4), IllegalStateException.class, "has 3 seats"),
                row("null capacity map", () -> new CourseCatalog(null), NullPointerException.class, "capacities"),
                row("negative capacity", () -> new CourseCatalog(Map.of("java", -1)), IllegalArgumentException.class, "must be >= 0"));
    }

    private static Arguments row(String name, Runnable call, Class<? extends RuntimeException> type, String part) {
        return Arguments.of(new Row(name, call, type, part));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void everyRuleThrowsTheDocumentedExceptionWithUsefulMessage(Row row) {
        RuntimeException thrown = assertThrows(row.expected(), row.call()::run, row.name());
        assertTrue(String.valueOf(thrown.getMessage()).contains(row.messagePart()),
                () -> row.name() + ": message was '" + thrown.getMessage() + "'");
    }

    @Test
    void nullValueInsideTheMapNamesTheOffendingKey() {
        Map<String, Integer> withNull = new HashMap<>();
        withNull.put("java", null);
        NullPointerException e = assertThrows(NullPointerException.class, () -> new CourseCatalog(withNull));
        assertTrue(e.getMessage().contains("java"));
    }

    @Test
    void failedEnrollChangesNothingAndConstructorCopiesItsInput() {
        Map<String, Integer> input = new HashMap<>(Map.of("java", 2));
        CourseCatalog c = new CourseCatalog(input);
        input.put("java", 99);
        assertThrows(IllegalStateException.class, () -> c.enroll("java", "ada", 3));
        assertEquals(Optional.of(2), c.remaining("java"));
        assertEquals(1, c.enroll("java", "ada", 1));
    }

    @Test
    void optionalIsAReturnTypeForRoutineAbsence() {
        CourseCatalog c = catalog();
        assertTrue(c.remaining("rust").isEmpty());
        assertEquals(3, c.remaining("java").orElseThrow());
        assertThrows(NullPointerException.class, () -> c.remaining(null));
    }

    @Test
    void orElseEvaluatesItsFallbackEagerlyAndOrElseGetDoesNot() {
        AtomicInteger evaluations = new AtomicInteger();
        Optional<String> present = Optional.of("value");
        String viaEager = DefaultLookup.eager(present, expensive(evaluations));
        assertEquals("value", viaEager);
        assertEquals(1, evaluations.get(), "argument was computed even though the Optional was present");
        String viaLazy = DefaultLookup.lazy(present, () -> expensive(evaluations));
        assertEquals("value", viaLazy);
        assertEquals(1, evaluations.get(), "supplier never ran");
        assertEquals("fallback", DefaultLookup.lazy(Optional.empty(), () -> expensive(evaluations)));
        assertEquals(2, evaluations.get());
    }

    @Test
    void requiredTurnsAbsenceIntoAnExceptionWithContext() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> DefaultLookup.required(Optional.empty(), "pricing rule"));
        assertTrue(e.getMessage().contains("pricing rule"));
    }

    private static String expensive(AtomicInteger counter) {
        counter.incrementAndGet();
        return "fallback";
    }
}
