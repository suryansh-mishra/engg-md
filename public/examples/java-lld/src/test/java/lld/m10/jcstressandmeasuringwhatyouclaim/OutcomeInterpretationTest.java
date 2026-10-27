package lld.m10.jcstressandmeasuringwhatyouclaim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import lld.m10.jcstressandmeasuringwhatyouclaim.OutcomeTable.Expectation;
import lld.m10.jcstressandmeasuringwhatyouclaim.OutcomeTable.Report;
import lld.m10.jcstressandmeasuringwhatyouclaim.OutcomeTable.Verdict;
import org.junit.jupiter.api.Test;

class OutcomeInterpretationTest {
    /** Hand-written for the store-buffering litmus; the tables below are NOT jcstress output. */
    private static final Map<String, Expectation> VOLATILE_TABLE = Map.of(
            "r1=0,r2=1", Expectation.ACCEPTABLE,
            "r1=1,r2=0", Expectation.ACCEPTABLE,
            "r1=1,r2=1", Expectation.ACCEPTABLE,
            "r1=0,r2=0", Expectation.FORBIDDEN);

    private static final Map<String, Expectation> PLAIN_TABLE = Map.of(
            "r1=0,r2=1", Expectation.ACCEPTABLE,
            "r1=1,r2=0", Expectation.ACCEPTABLE,
            "r1=1,r2=1", Expectation.ACCEPTABLE,
            "r1=0,r2=0", Expectation.INTERESTING);

    @Test
    void noForbiddenOutcomeIsReportedAsAbsenceOfEvidenceNotProof() {
        Report report = OutcomeTable.interpret(
                Map.of("r1=0,r2=1", 40L, "r1=1,r2=0", 55L, "r1=1,r2=1", 5L, "r1=0,r2=0", 0L), VOLATILE_TABLE);
        assertEquals(Verdict.NO_FORBIDDEN_OBSERVED, report.verdict());
        assertEquals(100, report.samples());
        assertTrue(report.interpretation().contains("not a proof"));
    }

    @Test
    void aSingleForbiddenObservationIsACounterExample() {
        Report report = OutcomeTable.interpret(
                Map.of("r1=0,r2=1", 1_000_000L, "r1=0,r2=0", 1L), VOLATILE_TABLE);
        assertEquals(Verdict.FORBIDDEN_OBSERVED, report.verdict());
        assertEquals(java.util.List.of("r1=0,r2=0"), report.forbiddenSeen());
    }

    @Test
    void theSameCountsAreInterestingNotForbiddenWhenTheSpecificationAllowsThem() {
        Map<String, Long> counts = Map.of("r1=0,r2=1", 10L, "r1=0,r2=0", 3L);
        assertEquals(Verdict.FORBIDDEN_OBSERVED, OutcomeTable.interpret(counts, VOLATILE_TABLE).verdict());
        assertEquals(Verdict.NO_FORBIDDEN_OBSERVED, OutcomeTable.interpret(counts, PLAIN_TABLE).verdict());
    }

    @Test
    void anOutcomeMissingFromTheTableMeansTheTableIsWrongAndIsNotIgnored() {
        Report report = OutcomeTable.interpret(Map.of("r1=2,r2=0", 4L), VOLATILE_TABLE);
        assertEquals(Verdict.UNEXPECTED_OUTCOME, report.verdict());
        assertEquals(java.util.List.of("r1=2,r2=0"), report.unexpected());
    }

    @Test
    void outcomesNeverSeenAreListedSoACoverageGapIsVisible() {
        Report report = OutcomeTable.interpret(Map.of("r1=1,r2=1", 100L), VOLATILE_TABLE);
        assertEquals(java.util.List.of("r1=0,r2=1", "r1=1,r2=0"), report.expectedButNeverSeen());
    }

    @Test
    void negativeCountsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> OutcomeTable.interpret(Map.of("r1=0,r2=1", -1L), VOLATILE_TABLE));
    }

    @Test
    void volatileStoreBufferingNeverShowsZeroZeroAndEverySampleIsCounted() {
        int iterations = 50_000;
        Map<String, Long> outcomes = StoreBufferingLitmus.run(true, iterations);
        assertEquals(iterations, outcomes.values().stream().mapToLong(Long::longValue).sum());
        assertEquals(0L, outcomes.get("r1=0,r2=0"), "volatile accesses are totally ordered (JLS 17.4.4)");
        Report report = OutcomeTable.interpret(outcomes, VOLATILE_TABLE);
        assertEquals(Verdict.NO_FORBIDDEN_OBSERVED, report.verdict());
    }

    @Test
    void plainStoreBufferingIsOnlyReportedBecauseAnyCountIsLegalAndMachineDependent() {
        int iterations = 20_000;
        Map<String, Long> outcomes = StoreBufferingLitmus.run(false, iterations);
        assertEquals(iterations, outcomes.values().stream().mapToLong(Long::longValue).sum());
        assertEquals(Verdict.NO_FORBIDDEN_OBSERVED, OutcomeTable.interpret(outcomes, PLAIN_TABLE).verdict());
    }
}
