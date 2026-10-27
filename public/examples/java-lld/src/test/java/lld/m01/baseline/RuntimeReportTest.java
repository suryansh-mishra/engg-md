package lld.m01.baseline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RuntimeReportTest {

    @Test
    void releaseNumberFromVersionStringIsTheFeatureRelease() {
        RuntimeReport report = RuntimeReport.of(Runtime.Version.parse("21.0.13"), "OpenJDK 64-Bit Server VM");

        assertEquals(21, report.feature());
        assertTrue(report.isBaseline());
    }

    @Test
    void newerRuntimeIsNotTheBaselineEvenThoughItCanRunReleaseTwentyOneBytecode() {
        RuntimeReport report = RuntimeReport.of(Runtime.Version.parse("26.0.1"), "vm");

        assertFalse(report.isBaseline());
        assertTrue(report.evidenceLine().contains("NOT baseline"));
    }

    @Test
    void currentRuntimeIsTheBaseline() {
        // The pom enforces [21,22); this restates it as a visible, readable check.
        RuntimeReport report = RuntimeReport.current();

        assertTrue(report.isBaseline(), report.evidenceLine());
    }

    @Test
    void nonPositiveFeatureIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RuntimeReport(0, "0", "vm"));
    }

    @Test
    void languageLevelProbeUsesFinalJava21Features() {
        assertEquals(9, LanguageLevelProbe.area(new LanguageLevelProbe.Square(3)));
        assertEquals("rectangle 2x5", LanguageLevelProbe.describe(new LanguageLevelProbe.Rectangle(2, 5)));
    }
}
