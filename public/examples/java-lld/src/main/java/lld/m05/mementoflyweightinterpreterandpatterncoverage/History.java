package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * The caretaker. It stores snapshots but never looks inside them. The history is bounded: once it holds
 * {@code capacity} snapshots the oldest is dropped, so the oldest states can no longer be reached.
 * Not thread safe.
 */
public final class History {
    private final Editor editor;
    private final int capacity;
    private final Deque<Editor.Snapshot> snapshots = new ArrayDeque<>();

    public History(Editor editor, int capacity) {
        this.editor = Objects.requireNonNull(editor, "editor");
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1");
        }
        this.capacity = capacity;
    }

    /** Call before a change you may want to undo. */
    public void checkpoint() {
        if (snapshots.size() == capacity) {
            snapshots.removeFirst();
        }
        snapshots.addLast(editor.save());
    }

    public void undo() {
        if (snapshots.isEmpty()) {
            throw new IllegalStateException("nothing to undo");
        }
        editor.restore(snapshots.removeLast());
    }

    public int size() {
        return snapshots.size();
    }
}
