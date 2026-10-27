package lld.m05.templatemethodandinheritancecost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import lld.m05.templatemethodandinheritancecost.LineImporter.Entry;
import lld.m05.templatemethodandinheritancecost.demo.Batch;
import lld.m05.templatemethodandinheritancecost.demo.GreeterBase;
import org.junit.jupiter.api.Test;

class TemplateMethodTest {
    private static final List<String> LINES = List.of("apple, 5", "", "pear,x", "fig,1,2", "plum,2");

    @Test
    void templateRunsTheFixedStepsAndReportsMalformedLines() {
        LineImporter.Report report = new CsvImporter().importAll(LINES);
        assertEquals(List.of(new Entry("apple", 5), new Entry("plum", 2)), report.accepted());
        assertEquals(List.of(
                "line 3: amount is not an int: x",
                "line 4: expected key,amount but got 3 fields"), report.rejected());
    }

    @Test
    void theTemplateMethodItselfCannotBeOverridden() throws Exception {
        int modifiers = LineImporter.class.getMethod("importAll", List.class).getModifiers();
        assertTrue(Modifier.isFinal(modifiers));
    }

    @Test
    void overridingTheAcceptHookChangesWhichEntriesSurvive() {
        LineImporter.Report report = new MinimumAmountImporter(3).importAll(LINES);
        assertEquals(List.of(new Entry("apple", 5)), report.accepted());
        assertEquals("line 5: filtered plum", report.rejected().get(2));
    }

    @Test
    void afterAcceptedHookSeesOnlyAcceptedEntries() {
        List<String> seen = new ArrayList<>();
        LineImporter importer = new CsvImporter() {
            @Override
            protected boolean accept(Entry entry) {
                return entry.amount() > 2;
            }

            @Override
            protected void afterAccepted(Entry entry) {
                seen.add(entry.key());
            }
        };
        importer.importAll(LINES);
        assertEquals(List.of("apple"), seen);
    }

    @Test
    void aFailingHookPropagatesInsteadOfBecomingARejection() {
        LineImporter importer = new CsvImporter() {
            @Override
            protected void afterAccepted(Entry entry) {
                throw new IllegalStateException("sink down");
            }
        };
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> importer.importAll(LINES));
        assertEquals("sink down", e.getMessage());
    }

    @Test
    void constructorDispatchSeesTheSubclassFieldBeforeItIsAssigned() {
        GreeterBase greeter = new GreeterBase.Polite("Dr");
        assertEquals("[null] hello", greeter.greeting());
    }

    @Test
    void overridingBothALoopAndItsStepDoubleCounts() {
        Batch.Counting batch = new Batch.Counting();
        batch.runAll(List.of("a", "b", "c"));
        assertEquals(6, batch.count());
    }

    @Test
    void strategyVersionGivesTheSameReportWithoutSubclassing() {
        List<String> seen = new ArrayList<>();
        StrategyImporter strategy = new StrategyImporter(
                CsvImporter::parseLine, entry -> entry.amount() >= 3, e -> seen.add(e.key()));
        LineImporter.Report fromStrategy = strategy.importAll(LINES);
        LineImporter.Report fromTemplate = new MinimumAmountImporter(3).importAll(LINES);
        assertEquals(fromTemplate, fromStrategy);
        assertEquals(List.of("apple"), seen);
    }
}
