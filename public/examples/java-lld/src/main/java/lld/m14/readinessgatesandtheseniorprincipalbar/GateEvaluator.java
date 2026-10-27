package lld.m14.readinessgatesandtheseniorprincipalbar;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lld.m14.rubricandscoring.Dimension;
import lld.m14.rubricandscoring.Rubric;
import lld.m14.rubricandscoring.Scorecard;

/**
 * The pass criteria of gates G1-G7 as code. Each method returns every failed condition, not just
 * the first, so a learner sees the complete gap. Mean comparisons use integer totals.
 */
public final class GateEvaluator {

    private GateEvaluator() {}

    public record GateResult(String gate, boolean passed, List<String> failures) {
        public GateResult {
            failures = List.copyOf(failures);
        }

        static GateResult of(String gate, List<String> failures) {
            return new GateResult(gate, failures.isEmpty(), failures);
        }
    }

    /** G1: the build is green and at least 10 of 12 trap questions are answered correctly. */
    public static GateResult g1(boolean buildGreen, int correctOfTwelve) {
        List<String> f = new ArrayList<>();
        if (!buildGreen) f.add("the 30-minute build is not green");
        if (correctOfTwelve < 10) f.add("only " + correctOfTwelve + " of 12 trap questions correct, need 10");
        return GateResult.of("G1", f);
    }

    /** G2: scope, six enforced invariants, state diagram, small API, six passing contract tests, dimensions 1-3 at 3+. */
    public static GateResult g2(int nonGoals, Map<String, String> invariantToEnforcer, boolean stateDiagram,
            int apiMethods, int passingContractTests, Scorecard card) {
        List<String> f = new ArrayList<>();
        if (nonGoals < 3) f.add("needs at least 3 non-goals, has " + nonGoals);
        long enforced = invariantToEnforcer.values().stream().filter(e -> e != null && !e.isBlank()).count();
        if (enforced < 6) f.add("needs at least 6 invariants each with an enforcer, has " + enforced);
        if (!stateDiagram) f.add("no state diagram");
        if (apiMethods > 8) f.add("API has " + apiMethods + " methods, limit is 8");
        if (passingContractTests < 6) f.add("needs at least 6 passing contract tests, has " + passingContractTests);
        for (Dimension d : List.of(Dimension.REQUIREMENTS, Dimension.MODEL, Dimension.API)) {
            if (card.scores().get(d) < 3) f.add(d.title() + " scored " + card.scores().get(d) + ", needs 3");
        }
        return GateResult.of("G2", f);
    }

    /** One diagnosed snippet. It counts only when every part is present and the defect class is one of the two. */
    public record Diagnosis(String snippet, String defectClass, String reason, String fix, String happensBeforeEdge) {
        boolean complete() {
            boolean classOk = "DATA_RACE".equals(defectClass) || "RACE_CONDITION".equals(defectClass);
            return classOk && !blank(reason) && !blank(fix) && !blank(happensBeforeEdge);
        }

        private static boolean blank(String s) {
            return s == null || s.isBlank();
        }
    }

    /** G3: at least 5 of 6 complete diagnoses, and deterministic fail-before/pass-after tests for at least 2. */
    public static GateResult g3(List<Diagnosis> diagnoses, int deterministicTests) {
        List<String> f = new ArrayList<>();
        long complete = diagnoses.stream().filter(Diagnosis::complete).count();
        if (complete < 5) f.add("only " + complete + " complete diagnoses of 6, need 5");
        if (deterministicTests < 2) f.add("needs 2 deterministic tests that fail before and pass after, has " + deterministicTests);
        return GateResult.of("G3", f);
    }

    /** G4: at least 7 of 8 scenarios name the right guarantor, and one design is amended to a versioned write. */
    public static GateResult g4(int correctGuarantors, boolean versionedWriteAmendment) {
        List<String> f = new ArrayList<>();
        if (correctGuarantors < 7) f.add("only " + correctGuarantors + " of 8 guarantors correct, need 7");
        if (!versionedWriteAmendment) f.add("no in-memory design amended to a versioned write");
        return GateResult.of("G4", f);
    }

    public record StudioRun(Scorecard card, boolean coreTestsGreenAtMinute60) {}

    /** G5: four timed studios; mean at least 3.0, no dimension below 2 in any, core tests green in at least 3. */
    public static GateResult g5(List<StudioRun> runs) {
        List<String> f = new ArrayList<>();
        if (runs.size() != 4) f.add("needs exactly 4 studio runs, has " + runs.size());
        int total = runs.stream().mapToInt(r -> Rubric.effectiveTotal(r.card())).sum();
        if (total * 10 < 30 * Rubric.DIMENSIONS * runs.size()) f.add("mean below 3.0 across studios");
        if (runs.stream().anyMatch(r -> r.card().scores().values().stream().anyMatch(s -> s < 2))) {
            f.add("a dimension scored below 2 in at least one studio");
        }
        if (runs.stream().filter(StudioRun::coreTestsGreenAtMinute60).count() < 3) {
            f.add("core tests were green at minute 60 in fewer than 3 studios");
        }
        return GateResult.of("G5", f);
    }

    public record MockAttempt(String promptName, LocalDate day, Scorecard card) {}

    /** G6: three 45-minute mocks on different days within three weeks, no prompt repeated, pass on 2 of 3, overall mean 3.0, no fatal fault. */
    public static GateResult g6(List<MockAttempt> attempts) {
        List<String> f = new ArrayList<>();
        if (attempts.size() != 3) {
            f.add("needs exactly 3 mocks, has " + attempts.size());
            return GateResult.of("G6", f);
        }
        Set<LocalDate> days = new HashSet<>();
        Set<String> prompts = new HashSet<>();
        LocalDate first = attempts.getFirst().day();
        LocalDate last = first;
        int passes = 0;
        int total = 0;
        for (MockAttempt a : attempts) {
            days.add(a.day());
            prompts.add(a.promptName());
            if (a.day().isBefore(first)) first = a.day();
            if (a.day().isAfter(last)) last = a.day();
            if (Rubric.evaluate(a.card()).passes()) passes++;
            total += Rubric.effectiveTotal(a.card());
            if (!a.card().faults().isEmpty()) f.add("fatal fault in the mock on " + a.day());
        }
        if (days.size() != 3) f.add("mocks must be on three different days");
        if (prompts.size() != 3) f.add("a prompt was repeated");
        if (ChronoUnit.DAYS.between(first, last) > 21) f.add("mocks span more than three weeks");
        if (passes < 2) f.add("only " + passes + " of 3 mocks met the pass criteria, need 2");
        if (total * 10 < 30 * Rubric.DIMENSIONS * 3) f.add("overall mean below 3.0");
        return GateResult.of("G6", f);
    }

    /** G7: 5 of 7 seeded defects found and ranked, a mock mean of 3.3, three non-obvious failure modes and an evolution plan. */
    public static GateResult g7(int defectsFoundAndRanked, Scorecard mock, int nonObviousFailureModes, boolean evolutionPlan) {
        List<String> f = new ArrayList<>();
        if (defectsFoundAndRanked < 5) f.add("only " + defectsFoundAndRanked + " of 7 defects found and ranked, need 5");
        if (!Rubric.meanAtLeast(Rubric.effectiveTotal(mock), 33)) f.add("mock mean below 3.3");
        if (nonObviousFailureModes < 3) f.add("note names " + nonObviousFailureModes + " non-obvious failure modes, needs 3");
        if (!evolutionPlan) f.add("no API-evolution plan");
        return GateResult.of("G7", f);
    }
}
