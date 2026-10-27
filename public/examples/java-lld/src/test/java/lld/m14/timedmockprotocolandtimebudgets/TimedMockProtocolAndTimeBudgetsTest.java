package lld.m14.timedmockprotocolandtimebudgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TimedMockProtocolAndTimeBudgetsTest {

    private final AtomicLong nanos = new AtomicLong(1_000_000_000L); // arbitrary non-zero origin

    private void advanceMinutes(long minutes) {
        nanos.addAndGet(TimeUnit.MINUTES.toNanos(minutes));
    }

    @ParameterizedTest(name = "45-minute mock, minute {0} is in {1}")
    @CsvSource({"0,CLARIFY", "4,CLARIFY", "5,MODEL", "12,API", "17,CORE_CODE", "34,CORE_CODE",
        "35,CONCURRENCY_AND_TESTS", "41,EXTENSIONS_AND_BOUNDARY", "44,EXTENSIONS_AND_BOUNDARY"})
    void budget45MatchesThePlanTable(long minute, Phase expected) {
        assertEquals(Optional.of(expected), MockFormat.MINUTES_45.phaseAt(minute));
    }

    @ParameterizedTest(name = "60-minute mock, minute {0} is in {1}")
    @CsvSource({"0,CLARIFY", "6,MODEL", "15,API", "22,CORE_CODE", "43,CORE_CODE",
        "44,CONCURRENCY_AND_TESTS", "54,EXTENSIONS_AND_BOUNDARY", "59,EXTENSIONS_AND_BOUNDARY"})
    void budget60MatchesThePlanTable(long minute, Phase expected) {
        assertEquals(Optional.of(expected), MockFormat.MINUTES_60.phaseAt(minute));
    }

    @Test
    void timeIsUpAtTheTotalAndPhaseLengthsSumToIt() {
        assertTrue(MockFormat.MINUTES_45.phaseAt(45).isEmpty());
        assertTrue(MockFormat.MINUTES_60.phaseAt(60).isEmpty());
        for (MockFormat format : MockFormat.values()) {
            int sum = 0;
            for (Phase phase : Phase.values()) {
                sum += format.phaseLength(phase);
            }
            assertEquals(format.totalMinutes(), sum);
        }
        assertEquals(18, MockFormat.MINUTES_45.phaseLength(Phase.CORE_CODE)); // core code gets the biggest block
        assertEquals(22, MockFormat.MINUTES_60.phaseLength(Phase.CORE_CODE));
    }

    @Test
    void onTimeSessionGetsNoAdvice() {
        MockSession session = new MockSession(MockFormat.MINUTES_45, nanos::get);
        advanceMinutes(4);
        assertTrue(session.advice().isEmpty());

        advanceMinutes(2); // minute 6: clock says MODEL
        session.declare(Phase.MODEL);
        assertEquals(0, session.phasesBehind());
        assertTrue(session.advice().isEmpty());
    }

    @Test
    void stillModellingAtMinuteTwentyIsTwoPhasesBehindAndToldToCutTheModel() {
        MockSession session = new MockSession(MockFormat.MINUTES_45, nanos::get);
        session.declare(Phase.MODEL);
        advanceMinutes(20); // clock says CORE_CODE (index 3); declared MODEL (index 1)

        assertEquals(2, session.phasesBehind());
        assertEquals(Optional.of(Phase.MODEL.cutIfLate()), session.advice());
    }

    @Test
    void sessionEndsAtTheTotalAndNeverCutsTheCriticalItems() {
        MockSession session = new MockSession(MockFormat.MINUTES_60, nanos::get);
        advanceMinutes(59);
        assertFalse(session.isOver());
        advanceMinutes(1);
        assertTrue(session.isOver());
        assertTrue(session.clockPhase().isEmpty());
        assertTrue(Phase.NEVER_CUT.contains("money not in double"));
        assertEquals(4, Phase.NEVER_CUT.size());
    }

    @Test
    void phasesCannotBeRevisitedAndTheTranscriptRecordsEachMove() {
        MockSession session = new MockSession(MockFormat.MINUTES_45, nanos::get);
        advanceMinutes(5);
        session.declare(Phase.MODEL);
        advanceMinutes(7);
        session.declare(Phase.API);

        assertThrows(IllegalArgumentException.class, () -> session.declare(Phase.CLARIFY));
        assertEquals(java.util.List.of("5' CLARIFY -> MODEL", "12' MODEL -> API"), session.transcript());
    }
}
