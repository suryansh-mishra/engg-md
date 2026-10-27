package lld.m05.compositeanditeratorcontracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import lld.m05.compositeanditeratorcontracts.demo.NaiveGroup;
import lld.m05.compositeanditeratorcontracts.demo.TransparentNode;
import org.junit.jupiter.api.Test;

class CompositeIteratorTest {
    /** root/{src/{a.java 10, b.java 20}, docs/{readme 5}, LICENSE 1} */
    private static Folder sample() {
        Folder root = new Folder("root");
        Folder src = new Folder("src");
        src.add(new FileEntry("a.java", 10)).add(new FileEntry("b.java", 20));
        Folder docs = new Folder("docs");
        docs.add(new FileEntry("readme", 5));
        root.add(src).add(docs).add(new FileEntry("LICENSE", 1));
        return root;
    }

    private static List<String> names(Iterable<Entry> entries) {
        List<String> out = new ArrayList<>();
        entries.forEach(e -> out.add(e.name()));
        return out;
    }

    @Test
    void sizeAggregatesLeavesThroughContainers() {
        Folder root = sample();
        assertEquals(36, root.size());
        assertEquals(30, ((Folder) root.find("src").orElseThrow()).size());
        assertEquals(0, new Folder("empty").size());
    }

    @Test
    void pathAndFindUseTheSameNames() {
        Folder root = sample();
        Entry b = root.find("src/b.java").orElseThrow();
        assertEquals("root/src/b.java", b.path());
        assertTrue(root.find("src/missing").isEmpty());
        assertTrue(root.find("LICENSE/x").isEmpty());
    }

    @Test
    void depthFirstVisitsParentsBeforeChildrenInInsertionOrder() {
        assertEquals(List.of("src", "a.java", "b.java", "docs", "readme", "LICENSE"), names(sample()));
    }

    @Test
    void breadthFirstVisitsLevelByLevel() {
        assertEquals(List.of("src", "docs", "LICENSE", "a.java", "b.java", "readme"), names(sample().breadthFirst()));
    }

    @Test
    void iteratorsOverTheSameTreeAreIndependent() {
        Folder root = sample();
        Iterator<Entry> one = root.iterator();
        Iterator<Entry> two = root.iterator();
        assertEquals("src", one.next().name());
        assertEquals("a.java", one.next().name());
        assertEquals("src", two.next().name());
        assertEquals("b.java", one.next().name());
    }

    @Test
    void iteratorFailsFastWhenTheTreeChangesEvenInANestedFolder() {
        Folder root = sample();
        Iterator<Entry> it = root.iterator();
        it.next();
        ((Folder) root.find("docs").orElseThrow()).add(new FileEntry("extra", 1));
        assertThrows(ConcurrentModificationException.class, it::next);
    }

    @Test
    void iteratorEndsCleanlyAndDoesNotSupportRemove() {
        Folder root = new Folder("r").add(new FileEntry("only", 1));
        Iterator<Entry> it = root.iterator();
        assertEquals("only", it.next().name());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
        assertThrows(UnsupportedOperationException.class, it::remove);
    }

    @Test
    void childrenIsASnapshot() {
        Folder root = sample();
        List<Entry> before = root.children();
        root.add(new FileEntry("new", 1));
        assertEquals(3, before.size());
        assertEquals(4, root.children().size());
        assertThrows(UnsupportedOperationException.class, () -> before.add(new FileEntry("x", 1)));
    }

    @Test
    void anEntryHasOneParentSoSizesAreNotCountedTwice() {
        Folder one = new Folder("one");
        Folder two = new Folder("two");
        FileEntry shared = new FileEntry("shared", 7);
        one.add(shared);
        assertThrows(IllegalStateException.class, () -> two.add(shared));
        assertEquals(7, one.size());
        assertEquals(0, two.size());
    }

    @Test
    void removeDetachesSoTheEntryCanMove() {
        Folder one = new Folder("one");
        Folder two = new Folder("two");
        FileEntry f = new FileEntry("f", 3);
        one.add(f);
        assertEquals(f, one.remove("f").orElseThrow());
        assertNull(f.parent());
        two.add(f);
        assertEquals("two/f", f.path());
        assertEquals(0, one.size());
        assertTrue(one.remove("f").isEmpty());
    }

    @Test
    void cyclesAreRefused() {
        Folder root = new Folder("root");
        Folder child = new Folder("child");
        root.add(child);
        assertThrows(IllegalArgumentException.class, () -> root.add(root));
        assertThrows(IllegalArgumentException.class, () -> child.add(root));
        Folder grand = new Folder("grand");
        child.add(grand);
        assertThrows(IllegalArgumentException.class, () -> grand.add(root));
        assertEquals(List.of("child", "grand"), names(root));
    }

    @Test
    void duplicateSiblingNamesAreRefused() {
        Folder root = new Folder("root").add(new FileEntry("a", 1));
        assertThrows(IllegalArgumentException.class, () -> root.add(new FileEntry("a", 2)));
        assertEquals(1, root.size());
    }

    @Test
    void depthLimitAppliesWhenAttachingAWholeSubtree() {
        Folder top = new Folder("top");
        Folder cursor = top;
        for (int i = 1; i < Folder.MAX_DEPTH; i++) {
            Folder next = new Folder("d" + i);
            cursor.add(next);
            cursor = next;
        }
        Folder tooDeep = new Folder("x").add(new FileEntry("leaf", 1));
        Folder last = cursor;
        assertThrows(IllegalArgumentException.class, () -> last.add(tooDeep));
        last.add(new FileEntry("leaf", 1));
        assertEquals(1, top.size());
    }

    @Test
    void namesAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new Folder(" "));
        assertThrows(IllegalArgumentException.class, () -> new FileEntry("a/b", 1));
        assertThrows(IllegalArgumentException.class, () -> new FileEntry("a", -1));
    }

    @Test
    void transparentCompositeFailsOnlyAtRunTime() {
        TransparentNode leaf = new TransparentNode.Leaf(1);
        TransparentNode group = new TransparentNode.Group();
        group.add(leaf);
        assertEquals(1, group.size());
        assertThrows(UnsupportedOperationException.class, () -> leaf.add(group));
    }

    @Test
    void naiveGroupDoubleCountsSharedChildrenAndNeverEndsOnACycle() {
        NaiveGroup shared = new NaiveGroup(5);
        NaiveGroup a = new NaiveGroup(1);
        NaiveGroup b = new NaiveGroup(1);
        NaiveGroup root = new NaiveGroup(0);
        a.add(shared);
        b.add(shared);
        root.add(a);
        root.add(b);
        assertEquals(12, root.boundedTotal(100));

        NaiveGroup x = new NaiveGroup(1);
        NaiveGroup y = new NaiveGroup(1);
        x.add(y);
        y.add(x);
        assertEquals(1000, x.boundedVisits(1000));
    }
}
