package lld.m14.whiteboarddiagramsandnarration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class WhiteboardDiagramsAndNarrationTest {

    private static DiagramRun cleanRun() {
        return new DiagramRun()
                .draw(DiagramStep.SCOPE_BOX, 1, "In: hold and confirm. Out: payments. Assume one venue.", "hold", "confirm")
                .draw(DiagramStep.ENTITIES_AND_OWNERSHIP, 3, "Show owns its seats because seat state must change together.", "Show", "Seat")
                .draw(DiagramStep.INVARIANT_LIST, 4, "One holder per seat, enforced in Show.", "I1: one holder")
                .draw(DiagramStep.STATE_DIAGRAM, 5, "Sold seats never become free: that transition fails.", "FREE", "HELD", "SOLD")
                .draw(DiagramStep.API_SIGNATURES, 6, "Callers get a result, not an exception, for a taken seat.", "hold(seat,user)")
                .draw(DiagramStep.MAIN_FLOW_SEQUENCE, 8, "Walk the happy path.", "client", "show")
                .draw(DiagramStep.CONCURRENCY_OVERLAY, 9, "Two callers can interleave here; this lock prevents it.", "lock")
                .draw(DiagramStep.TEST_LIST_AND_EXTENSIONS, 10, "These tests prove I1; waitlists change hold.", "T1");
    }

    @Test
    void aCompleteInOrderRunWithinBudgetHasNoProblems() {
        assertTrue(cleanRun().isClean(), () -> cleanRun().problems().toString());
    }

    @Test
    void missingStepsAreNamed() {
        DiagramRun run = new DiagramRun()
                .draw(DiagramStep.SCOPE_BOX, 1, "In and out.", "x")
                .draw(DiagramStep.ENTITIES_AND_OWNERSHIP, 2, "Root owns children.", "y");

        assertTrue(run.problems().contains("missing step CONCURRENCY_OVERLAY"));
        assertEquals(6, run.problems().size());
    }

    @Test
    void outOfOrderBlankClaimAndOverBudgetAreAllReported() {
        DiagramRun run = new DiagramRun()
                .draw(DiagramStep.SCOPE_BOX, 1, "In and out.", "a")
                .draw(DiagramStep.API_SIGNATURES, 3, "Signatures.", "b")
                .draw(DiagramStep.ENTITIES_AND_OWNERSHIP, 4, " ", "c")
                .draw(DiagramStep.INVARIANT_LIST, 5, "Invariants.", "d")
                .draw(DiagramStep.STATE_DIAGRAM, 6, "States.", "e")
                .draw(DiagramStep.MAIN_FLOW_SEQUENCE, 8, "Flow.", "f")
                .draw(DiagramStep.CONCURRENCY_OVERLAY, 9, "Overlay.", "g")
                .draw(DiagramStep.TEST_LIST_AND_EXTENSIONS, 11.5, "Tests.", "h");

        List<String> problems = run.problems();
        assertTrue(problems.contains("ENTITIES_AND_OWNERSHIP drawn after API_SIGNATURES: out of order"));
        assertTrue(problems.contains("ENTITIES_AND_OWNERSHIP drawn without a spoken claim"));
        assertTrue(problems.contains("finished at minute 11.5, budget is 10"));
    }

    @Test
    void codeLevelNoiseOnTheBoardIsFlagged() {
        DiagramRun run = cleanRun().draw(DiagramStep.TEST_LIST_AND_EXTENSIONS, 10, "More.", "getSeats()", "private final Map");

        assertEquals(2, run.problems().stream().filter(p -> p.startsWith("label belongs in code")).count());
    }
}
