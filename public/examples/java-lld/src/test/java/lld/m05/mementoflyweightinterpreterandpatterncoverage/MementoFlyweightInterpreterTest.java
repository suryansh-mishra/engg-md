package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import lld.m05.mementoflyweightinterpreterandpatterncoverage.PatternCatalog.Family;
import lld.m05.mementoflyweightinterpreterandpatterncoverage.demo.AliasingEditor;
import lld.m05.mementoflyweightinterpreterandpatterncoverage.demo.MutableTile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class MementoFlyweightInterpreterTest {
    @Test
    void undoRestoresLinesAndCursorFromTheLastCheckpoint() {
        Editor editor = new Editor();
        History history = new History(editor, 5);
        editor.append("one");
        history.checkpoint();
        editor.append("two");
        editor.replace(0, "ONE");
        history.undo();
        assertEquals(List.of("one"), editor.lines());
        assertEquals(0, editor.cursor());
        assertThrows(IllegalStateException.class, history::undo);
    }

    @Test
    void laterEditsDoNotChangeAnAlreadySavedSnapshot() {
        Editor editor = new Editor();
        editor.append("a");
        Editor.Snapshot snapshot = editor.save();
        editor.append("b");
        editor.restore(snapshot);
        assertEquals(List.of("a"), editor.lines());
        editor.append("c");
        editor.restore(snapshot);
        assertEquals(List.of("a"), editor.lines());
    }

    @Test
    void aMementoThatKeepsTheLiveListChangesWithTheEditor() {
        AliasingEditor editor = new AliasingEditor();
        editor.append("a");
        AliasingEditor.Memento memento = editor.save();
        editor.append("b");
        editor.restore(memento);
        assertEquals(List.of("a", "b"), editor.lines());
    }

    @Test
    void historyIsBoundedAndForgetsTheOldestSnapshot() {
        Editor editor = new Editor();
        History history = new History(editor, 2);
        for (String s : List.of("a", "b", "c")) {
            history.checkpoint();
            editor.append(s);
        }
        assertEquals(2, history.size());
        history.undo();
        history.undo();
        assertEquals(List.of("a"), editor.lines());
        assertThrows(IllegalStateException.class, history::undo);
        assertThrows(IllegalArgumentException.class, () -> new History(editor, 0));
    }

    @Test
    void aSnapshotCannotBeRestoredIntoADifferentEditor() {
        Editor first = new Editor();
        Editor second = new Editor();
        first.append("x");
        Editor.Snapshot snapshot = first.save();
        assertThrows(IllegalArgumentException.class, () -> second.restore(snapshot));
        assertTrue(second.lines().isEmpty());
    }

    @Test
    void manyCellsShareFewTileObjects() {
        TilePool pool = new TilePool();
        TileType grass = pool.intern("grass", '.', true);
        TileType rock = pool.intern("rock", '#', false);
        TileMap map = new TileMap(100, 100, grass);
        for (int i = 0; i < 100; i += 10) {
            map.set(i, i, rock);
        }
        assertEquals(2, map.distinctObjects());
        assertEquals(2, pool.size());
        assertSame(grass, pool.intern("grass", '.', true));
        assertSame(map.at(0, 1), map.at(99, 99));
        assertEquals('#', map.row(10).charAt(10));
        assertEquals("rock@10,10 (blocked)", map.at(10, 10).describe(10, 10));
        assertEquals("grass@3,4", map.at(3, 4).describe(3, 4));
    }

    @Test
    void conflictingRedefinitionOfAPooledNameIsRejected() {
        TilePool pool = new TilePool();
        pool.intern("grass", '.', true);
        assertThrows(IllegalArgumentException.class, () -> pool.intern("grass", '.', false));
        assertEquals(1, pool.size());
        assertThrows(IndexOutOfBoundsException.class,
                () -> new TileMap(2, 2, pool.intern("grass", '.', true)).at(2, 0));
    }

    @Test
    void aMutableSharedTileChangesEveryCellAtOnce() {
        MutableTile shared = new MutableTile();
        MutableTile[] cells = new MutableTile[3];
        Arrays.fill(cells, shared);
        cells[0].setWalkable(false);
        assertFalse(cells[2].walkable());
    }

    @Test
    void parserHonoursPrecedenceAssociativityAndParentheses() {
        assertEquals("(2 + (3 * 4))", ExpressionParser.parse("2 + 3 * 4").toString());
        assertEquals("((10 - 3) - 2)", ExpressionParser.parse("10-3-2").toString());
        assertEquals(5L, ExpressionParser.parse("10-3-2").eval(Map.of()));
        assertEquals(20L, ExpressionParser.parse("(2+3)*4").eval(Map.of()));
        assertEquals(-3L, ExpressionParser.parse("-(1+2)").eval(Map.of()));
        assertEquals(14L, ExpressionParser.parse("a*b + c").eval(Map.of("a", 3L, "b", 4L, "c", 2L)));
    }

    @Test
    void malformedInputAndUnboundVariablesFailWithExpressionException() {
        assertThrows(ExpressionException.class, () -> ExpressionParser.parse("1 +"));
        assertThrows(ExpressionException.class, () -> ExpressionParser.parse("(1 + 2"));
        assertThrows(ExpressionException.class, () -> ExpressionParser.parse("1 2"));
        assertThrows(ExpressionException.class, () -> ExpressionParser.parse("1 $ 2"));
        assertThrows(ExpressionException.class, () -> ExpressionParser.parse("99999999999999999999"));
        ExpressionException unbound = assertThrows(ExpressionException.class,
                () -> ExpressionParser.parse("x + 1").eval(Map.of()));
        assertEquals("unbound variable x", unbound.getMessage());
    }

    @Test
    void arithmeticProblemsAreReportedNotWrappedOrHidden() {
        assertThrows(ArithmeticException.class, () -> ExpressionParser.parse("1 / 0").eval(Map.of()));
        Map<String, Long> big = Map.of("m", Long.MAX_VALUE, "n", Long.MIN_VALUE);
        assertThrows(ArithmeticException.class, () -> ExpressionParser.parse("m + 1").eval(big));
        assertThrows(ArithmeticException.class, () -> ExpressionParser.parse("n / -1").eval(big));
    }

    @Test
    void inputLengthAndNestingAreBounded() {
        String deep = "(".repeat(ExpressionParser.MAX_DEPTH + 1) + "1" + ")".repeat(ExpressionParser.MAX_DEPTH + 1);
        assertThrows(ExpressionException.class, () -> ExpressionParser.parse(deep));
        String ok = "(".repeat(ExpressionParser.MAX_DEPTH - 1) + "1" + ")".repeat(ExpressionParser.MAX_DEPTH - 1);
        assertEquals(1L, ExpressionParser.parse(ok).eval(Map.of()));
        assertThrows(ExpressionException.class,
                () -> ExpressionParser.parse("1+".repeat(ExpressionParser.MAX_LENGTH) + "1"));
        assertThrows(ExpressionException.class, () -> ExpressionParser.parse("-".repeat(1000) + "1"));
    }

    @Test
    void coverageMapNamesEachOfTheTwentyThreePatternsOnce() {
        assertEquals(23, PatternCatalog.values().length);
        assertEquals(5, PatternCatalog.inFamily(Family.CREATIONAL).size());
        assertEquals(7, PatternCatalog.inFamily(Family.STRUCTURAL).size());
        assertEquals(11, PatternCatalog.inFamily(Family.BEHAVIORAL).size());
        assertEquals(23, new HashSet<>(Arrays.stream(PatternCatalog.values()).map(PatternCatalog::displayName).toList()).size());
    }
}
