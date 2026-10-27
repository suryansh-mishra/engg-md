package lld.m14.rubricandscoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RubricAndScoringTest {

    // order: requirements, model*, api, code*, concurrency*, testing, tradeoffs   (* = critical)

    @Test
    void sevenDimensionsOfWhichExactlyThreeAreCritical() {
        assertEquals(7, Rubric.DIMENSIONS);
        List<Dimension> critical = List.of(Dimension.values()).stream().filter(Dimension::critical).toList();
        assertEquals(List.of(Dimension.MODEL, Dimension.CODE, Dimension.CONCURRENCY), critical);
    }

    @Test
    void allThreesPassButIsNotSenior() {
        Rubric.Verdict verdict = Rubric.evaluate(Scorecard.of(3, 3, 3, 3, 3, 3, 3));

        assertTrue(verdict.passes());
        assertFalse(verdict.seniorBar());
        assertEquals(List.of("senior bar needs mean 3.3 or better"), verdict.reasons());
    }

    @Test
    void aCriticalDimensionBelowThreeFailsEvenWithAHighMean() {
        Rubric.Verdict verdict = Rubric.evaluate(Scorecard.of(4, 4, 4, 4, 2, 4, 4));

        assertFalse(verdict.passes());
        assertTrue(verdict.reasons().stream().anyMatch(r -> r.contains("Concurrency and failure is critical")));
    }

    @Test
    void aNonCriticalDimensionOfOneFailsTheFloor() {
        Rubric.Verdict verdict = Rubric.evaluate(Scorecard.of(4, 4, 4, 4, 4, 1, 4));

        assertFalse(verdict.passes());
        assertTrue(verdict.reasons().stream().anyMatch(r -> r.contains("Testing scored 1")));
    }

    @Test
    void aFatalFaultCapsTheMeanAtTwoSoPerfectScoresStillFail() {
        Scorecard perfectButDouble = Scorecard.of(false, Set.of(FatalFault.MONEY_IN_DOUBLE), 4, 4, 4, 4, 4, 4, 4);

        assertEquals(14, Rubric.effectiveTotal(perfectButDouble));
        Rubric.Verdict verdict = Rubric.evaluate(perfectButDouble);
        assertFalse(verdict.passes());
        assertFalse(verdict.seniorBar());
    }

    @ParameterizedTest(name = "total {0}: passes mean 3.0 = {1}, reaches mean 3.3 = {2}")
    @CsvSource({"20,false,false", "21,true,false", "23,true,false", "24,true,true", "28,true,true"})
    void meanThresholdsAreExactInIntegerArithmetic(int total, boolean atThree, boolean atThreePointThree) {
        assertEquals(atThree, Rubric.meanAtLeast(total, 30));
        assertEquals(atThreePointThree, Rubric.meanAtLeast(total, 33));
    }

    @Test
    void seniorBarNeedsBothTheMeanAndAnUnpromptedProductionBoundary() {
        int[] strong = {4, 3, 3, 4, 3, 3, 4}; // total 24, all critical >= 3
        Rubric.Verdict silent = Rubric.evaluate(Scorecard.of(false, EnumSet.noneOf(FatalFault.class), strong));
        Rubric.Verdict spoken = Rubric.evaluate(Scorecard.of(true, EnumSet.noneOf(FatalFault.class), strong));

        assertTrue(silent.passes());
        assertFalse(silent.seniorBar());
        assertTrue(spoken.seniorBar());
    }

    @Test
    void scorecardsRejectMissingOrOutOfRangeScores() {
        assertThrows(IllegalArgumentException.class, () -> Scorecard.of(3, 3, 3));
        assertThrows(IllegalArgumentException.class, () -> Scorecard.of(5, 3, 3, 3, 3, 3, 3));
        assertThrows(IllegalArgumentException.class, () -> Scorecard.of(-1, 3, 3, 3, 3, 3, 3));
    }
}
