package lld.m05.commandvisitorandthepatternbudget;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import lld.m05.commandvisitorandthepatternbudget.PatternBudget.Decision;
import lld.m05.commandvisitorandthepatternbudget.PatternBudget.Proposal;
import lld.m05.commandvisitorandthepatternbudget.PatternBudget.Verdict;
import lld.m05.commandvisitorandthepatternbudget.demo.OverloadPrinter;
import org.junit.jupiter.api.Test;

class CommandVisitorTest {
    @Test
    void undoAndRedoWalkTheHistoryInOrder() {
        Editor ed = new Editor(10);
        ed.execute(new Insert(0, "Hello"));
        ed.execute(new Insert(5, " World"));
        ed.execute(new Delete(0, 1));
        assertEquals("ello World", ed.text());
        assertTrue(ed.undo());
        assertEquals("Hello World", ed.text());
        assertTrue(ed.undo());
        assertEquals("Hello", ed.text());
        assertTrue(ed.redo());
        assertEquals("Hello World", ed.text());
        assertEquals(1, ed.redoDepth());
    }

    @Test
    void aNewCommandClearsTheRedoStack() {
        Editor ed = new Editor(10);
        ed.execute(new Insert(0, "ab"));
        ed.undo();
        assertEquals(1, ed.redoDepth());
        ed.execute(new Insert(0, "z"));
        assertEquals(0, ed.redoDepth());
        assertFalse(ed.redo());
        assertEquals("z", ed.text());
    }

    @Test
    void undoOnEmptyHistoryIsFalseNotAnException() {
        assertFalse(new Editor(3).undo());
    }

    @Test
    void failedCommandLeavesBufferAndHistoryUntouched() {
        Editor ed = new Editor(10);
        ed.execute(new Insert(0, "abc"));
        assertThrows(IndexOutOfBoundsException.class, () -> ed.execute(new Delete(1, 50)));
        assertThrows(IndexOutOfBoundsException.class, () -> ed.execute(new Insert(9, "x")));
        assertEquals("abc", ed.text());
        assertEquals(List.of("insert 'abc' at 0"), ed.undoHistory());
    }

    @Test
    void undoingOutOfOrderIsRefusedNotSilentlyWrong() {
        TextBuffer buf = new TextBuffer();
        Insert first = new Insert(0, "Hello");
        Insert second = new Insert(5, " World");
        first.apply(buf);
        second.apply(buf);
        buf.delete(0, 5);
        assertThrows(IllegalStateException.class, () -> second.undo(buf));
        assertEquals(" World", buf.text());
    }

    @Test
    void undoBeforeApplyIsRefused() {
        assertThrows(IllegalStateException.class, () -> new Insert(0, "x").undo(new TextBuffer()));
        assertThrows(IllegalStateException.class, () -> new Delete(0, 1).undo(new TextBuffer()));
    }

    @Test
    void compositeIsAllOrNothing() {
        Editor ed = new Editor(10);
        ed.execute(new Insert(0, "abc"));
        CompositeEdit macro = new CompositeEdit(List.of(new Insert(3, "d"), new Insert(4, "e"), new Delete(10, 1)));
        assertThrows(IndexOutOfBoundsException.class, () -> ed.execute(macro));
        assertEquals("abc", ed.text());
        ed.execute(new CompositeEdit(List.of(new Insert(3, "d"), new Insert(4, "e"))));
        assertEquals("abcde", ed.text());
        ed.undo();
        assertEquals("abc", ed.text());
    }

    @Test
    void historyIsBounded() {
        Editor ed = new Editor(2);
        ed.execute(new Insert(0, "a"));
        ed.execute(new Insert(1, "b"));
        ed.execute(new Insert(2, "c"));
        assertEquals(List.of("insert 'c' at 2", "insert 'b' at 1"), ed.undoHistory());
        assertTrue(ed.undo());
        assertTrue(ed.undo());
        assertFalse(ed.undo());
        assertEquals("a", ed.text());
    }

    private static Node doc() {
        return new Node.Seq(List.of(
                new Node.Text("Fish & "),
                new Node.Bold(new Node.Text("chips <now>")),
                new Node.Text(" ready")));
    }

    @Test
    void visitorAndSealedSwitchComputeTheSameResults() {
        Node doc = doc();
        String expected = "Fish &amp; <b>chips &lt;now></b> ready";
        assertEquals(expected, doc.accept(new HtmlVisitor()));
        assertEquals(expected, NodeOps.html(doc));
        assertEquals(5, doc.accept(new WordCountVisitor()));
        assertEquals(5, NodeOps.wordCount(doc));
    }

    @Test
    void aStatefulVisitorMustNotBeReusedAcrossTraversals() {
        WordCountVisitor v = new WordCountVisitor();
        assertEquals(5, doc().accept(v));
        assertEquals(10, doc().accept(v));
        assertEquals(5, doc().accept(new WordCountVisitor()));
    }

    @Test
    void overloadsAreChosenByDeclaredTypeSoTheyAreNotDoubleDispatch() {
        OverloadPrinter p = new OverloadPrinter();
        Node declaredAsNode = new Node.Text("x");
        Node.Text declaredAsText = new Node.Text("x");
        assertEquals("generic node", p.print(declaredAsNode));
        assertEquals("text node", p.print(declaredAsText));
        assertEquals("generic node;generic node;", p.printAll(List.of(declaredAsNode, declaredAsText)));
    }

    @Test
    void worksheetAdoptsWhenAChangeIsNamedVariantsExistAndNothingSimplerWorks() {
        Decision d = PatternBudget.decide(new Proposal("parking lot", "Strategy",
                "allocation policy varies per lot", 3, ""));
        assertEquals(Verdict.ADOPT, d.verdict());
        assertTrue(d.reason().contains("allocation policy"));
    }

    @Test
    void worksheetRejectsFourBadProposalsForDifferentReasons() {
        Decision singleton = PatternBudget.decide(new Proposal("loan service", "Singleton",
                "one shared service", 1, "construct once in the composition root and pass it in"));
        Decision factory = PatternBudget.decide(new Proposal("endpoint", "Factory Method",
                "subclass picks the product", 1, ""));
        Decision visitor = PatternBudget.decide(new Proposal("document nodes", "Visitor",
                "new operations over a closed hierarchy", 2, "sealed interface with an exhaustive switch"));
        Decision nothing = PatternBudget.decide(new Proposal("any", "Bridge", " ", 5, ""));
        assertEquals(Verdict.REJECT, singleton.verdict());
        assertTrue(singleton.reason().startsWith("simpler tool"));
        assertEquals(Verdict.REJECT, factory.verdict());
        assertTrue(factory.reason().contains("only 1 variant today"));
        assertEquals(Verdict.REJECT, visitor.verdict());
        assertTrue(visitor.reason().contains("sealed"));
        assertEquals(Verdict.REJECT, nothing.verdict());
        assertTrue(nothing.reason().startsWith("no change named"));
    }

    @Test
    void worksheetAppliedToFourEarlierDesigns() {
        List<Proposal> earlier = List.of(
                new Proposal("05.04 loan service", "Singleton", "one shared LoanService", 1,
                        "construct once in the composition root and pass it in"),
                new Proposal("05.05 parking lot", "Strategy", "allocation policy chosen per lot", 3, ""),
                new Proposal("05.06 endpoint", "Factory Method", "subclass picks the Endpoint class", 1, ""),
                new Proposal("05.07 inventory", "Observer", "unknown subscribers react to stock changes", 3, ""));
        List<Verdict> verdicts = earlier.stream().map(p -> PatternBudget.decide(p).verdict()).toList();
        assertEquals(List.of(Verdict.REJECT, Verdict.ADOPT, Verdict.REJECT, Verdict.ADOPT), verdicts);
    }
}
