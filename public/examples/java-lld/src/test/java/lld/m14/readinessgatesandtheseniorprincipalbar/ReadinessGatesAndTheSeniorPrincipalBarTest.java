package lld.m14.readinessgatesandtheseniorprincipalbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lld.m14.rubricandscoring.FatalFault;
import lld.m14.rubricandscoring.Scorecard;
import lld.m14.readinessgatesandtheseniorprincipalbar.GateEvaluator.Diagnosis;
import lld.m14.readinessgatesandtheseniorprincipalbar.GateEvaluator.MockAttempt;
import lld.m14.readinessgatesandtheseniorprincipalbar.GateEvaluator.StudioRun;
import org.junit.jupiter.api.Test;

class ReadinessGatesAndTheSeniorPrincipalBarTest {

    // ---------- G1: the answer key in the lesson is exactly what these run ----------

    @Test
    void g1TrapAnswersMatchTheLessonKey() {
        assertEquals("contains=false,size=1", G1Traps.q01MutatedKey());
        assertTrue(G1Traps.q02Erasure());
        assertEquals(9, G1Traps.q03Aliasing());
        assertEquals(List.of(1, 4, 5), G1Traps.q04PriorityQueuePollOrder());
        assertEquals("tree=1,hash=2", G1Traps.q05ComparatorVersusEquals());
        assertTrue(G1Traps.q06IntegerCacheGuaranteedRange());
        assertEquals("[10, 30] then [30]", G1Traps.q07RemoveOverload());
        assertFalse(G1Traps.q08FloatingPoint());
        assertEquals(2, G1Traps.q09FinallyReturn());
        assertEquals(Integer.MIN_VALUE, G1Traps.q10AbsOfMinValue());
        assertFalse(G1Traps.q11RecordWithArray());
        assertEquals("view=2,snapshot=1", G1Traps.q12ViewVersusSnapshot());
    }

    // ---------- prompts ----------

    @Test
    void promptBankHasTheEightNamedPromptsEachWithAssessableCriteria() {
        assertEquals(List.of("ATM", "Connect Four", "In-memory file system", "Text editor with undo",
                "In-process pub/sub", "Logging framework", "Limit order book", "URL shortener (class design)"),
                PromptBank.ALL.stream().map(PromptBank.Prompt::name).toList());
        for (PromptBank.Prompt p : PromptBank.ALL) {
            assertTrue(p.criteria().size() >= 6, p.name());
            assertFalse(p.statement().isBlank(), p.name());
        }
    }

    @Test
    void drawIsReproducibleAndNeverRepeatsAUsedPrompt() {
        List<PromptBank.Prompt> first = PromptBank.draw(7L, 3, Set.of());
        assertEquals(first, PromptBank.draw(7L, 3, Set.of()));
        assertEquals(3, new HashSet<>(first.stream().map(PromptBank.Prompt::name).toList()).size());

        Set<String> used = new HashSet<>(first.stream().map(PromptBank.Prompt::name).toList());
        List<PromptBank.Prompt> next = PromptBank.draw(8L, 3, used);
        assertTrue(next.stream().noneMatch(p -> used.contains(p.name())));
        assertThrows(IllegalArgumentException.class, () -> PromptBank.draw(1L, 6, used));
    }

    // ---------- gate evaluator ----------

    private static final Scorecard THREES = Scorecard.of(3, 3, 3, 3, 3, 3, 3);
    private static final Scorecard STRONG = Scorecard.of(4, 3, 3, 4, 3, 3, 4); // total 24

    @Test
    void g1NeedsAGreenBuildAndTenOfTwelve() {
        assertTrue(GateEvaluator.g1(true, 10).passed());
        assertEquals(1, GateEvaluator.g1(false, 12).failures().size());
        assertFalse(GateEvaluator.g1(true, 9).passed());
    }

    @Test
    void g2ListsEveryUnmetCondition() {
        Map<String, String> five = Map.of("I1", "Seat", "I2", "Show", "I3", "Hold", "I4", "Seat", "I5", "Show");
        GateEvaluator.GateResult result = GateEvaluator.g2(2, five, false, 9, 4, Scorecard.of(2, 3, 3, 3, 3, 3, 3));

        assertFalse(result.passed());
        assertEquals(6, result.failures().size());
        assertTrue(GateEvaluator.g2(3, Map.of("1", "a", "2", "b", "3", "c", "4", "d", "5", "e", "6", "f"),
                true, 8, 6, THREES).passed());
    }

    @Test
    void g3CountsOnlyCompleteDiagnosesAndNeedsTwoDeterministicTests() {
        Diagnosis ok = new Diagnosis("s", "RACE_CONDITION", "check then act is not atomic (API: ConcurrentHashMap#putIfAbsent)",
                "use putIfAbsent", "monitor unlock happens-before the next lock");
        Diagnosis noEdge = new Diagnosis("s", "DATA_RACE", "no happens-before", "volatile", " ");
        Diagnosis badClass = new Diagnosis("s", "BUG", "r", "f", "e");

        assertTrue(GateEvaluator.g3(List.of(ok, ok, ok, ok, ok, noEdge), 2).passed());
        assertEquals(2, GateEvaluator.g3(List.of(ok, ok, ok, ok, noEdge, badClass), 1).failures().size());
    }

    @Test
    void g4AndG5ApplyTheirThresholds() {
        assertTrue(GateEvaluator.g4(7, true).passed());
        assertFalse(GateEvaluator.g4(7, false).passed());
        assertFalse(GateEvaluator.g4(6, true).passed());

        StudioRun green = new StudioRun(THREES, true);
        StudioRun red = new StudioRun(THREES, false);
        assertTrue(GateEvaluator.g5(List.of(green, green, green, red)).passed());
        assertFalse(GateEvaluator.g5(List.of(green, green, red, red)).passed());
        assertFalse(GateEvaluator.g5(List.of(green, green, green, new StudioRun(Scorecard.of(4, 4, 4, 4, 4, 1, 4), true))).passed());
    }

    @Test
    void g6RequiresDistinctDaysDistinctPromptsAndTwoPasses() {
        LocalDate d1 = LocalDate.of(2025, 3, 3);
        MockAttempt a = new MockAttempt("ATM", d1, THREES);
        MockAttempt b = new MockAttempt("Limit order book", d1.plusDays(6), THREES);
        MockAttempt c = new MockAttempt("In-process pub/sub", d1.plusDays(13), Scorecard.of(3, 3, 3, 3, 2, 4, 4));

        // c fails its own pass criteria (critical concurrency = 2) but two of three pass and the total is 64 >= 63
        assertTrue(GateEvaluator.g6(List.of(a, b, c)).passed());
    }

    @Test
    void g6RejectsRepeatedPromptsSameDayLongSpansAndFatalFaults() {
        LocalDate d1 = LocalDate.of(2025, 3, 3);
        MockAttempt a = new MockAttempt("ATM", d1, THREES);

        assertFalse(GateEvaluator.g6(List.of(a, new MockAttempt("ATM", d1.plusDays(2), THREES),
                new MockAttempt("Connect Four", d1.plusDays(4), THREES))).passed());
        assertFalse(GateEvaluator.g6(List.of(a, new MockAttempt("Connect Four", d1, THREES),
                new MockAttempt("Limit order book", d1.plusDays(4), THREES))).passed());
        assertFalse(GateEvaluator.g6(List.of(a, new MockAttempt("Connect Four", d1.plusDays(10), THREES),
                new MockAttempt("Limit order book", d1.plusDays(22), THREES))).passed());

        Scorecard fatal = Scorecard.of(false, Set.of(FatalFault.MONEY_IN_DOUBLE), 4, 4, 4, 4, 4, 4, 4);
        GateEvaluator.GateResult withFault = GateEvaluator.g6(List.of(a,
                new MockAttempt("Connect Four", d1.plusDays(3), THREES),
                new MockAttempt("Limit order book", d1.plusDays(9), fatal)));
        assertFalse(withFault.passed());
        assertTrue(withFault.failures().stream().anyMatch(s -> s.startsWith("fatal fault")));
    }

    @Test
    void g7NeedsDefectsAMockMeanOfThreePointThreeAndAWrittenNote() {
        assertTrue(GateEvaluator.g7(5, STRONG, 3, true).passed());
        assertFalse(GateEvaluator.g7(4, STRONG, 3, true).passed());
        assertFalse(GateEvaluator.g7(5, THREES, 3, true).passed());
        assertEquals(2, GateEvaluator.g7(5, STRONG, 2, false).failures().size());
    }
}
