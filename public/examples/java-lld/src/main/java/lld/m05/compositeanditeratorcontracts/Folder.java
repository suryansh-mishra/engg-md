package lld.m05.compositeanditeratorcontracts;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;

/**
 * Composite: owns its children. Contracts: one parent per entry, unique sibling names, no cycles,
 * depth at most {@link #MAX_DEPTH}, and iterators fail fast when the tree under them changes.
 */
public final class Folder extends Entry implements Iterable<Entry> {
    public static final int MAX_DEPTH = 32;
    private final Map<String, Entry> children = new LinkedHashMap<>();
    private int modCount;

    public Folder(String name) {
        super(name);
    }

    public Folder add(Entry child) {
        Objects.requireNonNull(child, "child");
        if (child == this || root() == child) {
            throw new IllegalArgumentException("adding " + child.name() + " would create a cycle");
        }
        if (child.parent != null) {
            throw new IllegalStateException(child.path() + " already has a parent; remove it first");
        }
        if (children.containsKey(child.name())) {
            throw new IllegalArgumentException("duplicate name in " + path() + ": " + child.name());
        }
        if (depth() + 1 + child.height() > MAX_DEPTH) {
            throw new IllegalArgumentException("tree would be deeper than " + MAX_DEPTH);
        }
        children.put(child.name(), child);
        child.parent = this;
        touch();
        return this;
    }

    public Optional<Entry> remove(String name) {
        Entry removed = children.remove(name);
        if (removed == null) {
            return Optional.empty();
        }
        removed.parent = null;
        touch();
        return Optional.of(removed);
    }

    public Optional<Entry> find(String relativePath) {
        Entry current = this;
        for (String part : relativePath.split("/")) {
            if (!(current instanceof Folder f) || !f.children.containsKey(part)) {
                return Optional.empty();
            }
            current = f.children.get(part);
        }
        return Optional.of(current);
    }

    /** A snapshot: later changes to the folder do not change the returned list. */
    public List<Entry> children() {
        return List.copyOf(children.values());
    }

    @Override
    public long size() {
        long total = 0;
        for (Entry child : children.values()) {
            total = Math.addExact(total, child.size());
        }
        return total;
    }

    @Override
    int height() {
        int tallest = 0;
        for (Entry child : children.values()) {
            tallest = Math.max(tallest, 1 + child.height());
        }
        return tallest;
    }

    private void touch() {
        for (Folder f = this; f != null; f = f.parent) {
            f.modCount++;
        }
    }

    /** Depth-first, parents before children, in insertion order, excluding this folder. */
    @Override
    public Iterator<Entry> iterator() {
        return new TreeIterator(false);
    }

    /** Level by level, in insertion order, excluding this folder. */
    public Iterable<Entry> breadthFirst() {
        return () -> new TreeIterator(true);
    }

    private final class TreeIterator implements Iterator<Entry> {
        private final Deque<Entry> pending = new ArrayDeque<>();
        private final boolean breadthFirst;
        private final int expected = modCount;

        TreeIterator(boolean breadthFirst) {
            this.breadthFirst = breadthFirst;
            pushChildren(Folder.this);
        }

        private void pushChildren(Folder folder) {
            List<Entry> kids = new ArrayList<>(folder.children.values());
            if (breadthFirst) {
                kids.forEach(pending::addLast);
            } else {
                for (int i = kids.size() - 1; i >= 0; i--) {
                    pending.addFirst(kids.get(i));
                }
            }
        }

        @Override
        public boolean hasNext() {
            return !pending.isEmpty();
        }

        @Override
        public Entry next() {
            if (modCount != expected) {
                throw new ConcurrentModificationException("tree under " + path() + " changed during iteration");
            }
            Entry next = pending.pollFirst();
            if (next == null) {
                throw new NoSuchElementException();
            }
            if (next instanceof Folder f) {
                pushChildren(f);
            }
            return next;
        }
    }
}
