package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The originator. It can save its state into an opaque {@link Snapshot} and restore from one. The snapshot
 * copies the line list, so later edits cannot change it. Not thread safe.
 */
public final class Editor {
    /** Opaque to everyone but the editor that made it: the fields are private and there are no accessors. */
    public static final class Snapshot {
        private final Editor owner;
        private final List<String> lines;
        private final int cursor;

        private Snapshot(Editor owner, List<String> lines, int cursor) {
            this.owner = owner;
            this.lines = List.copyOf(lines);
            this.cursor = cursor;
        }

        @Override
        public String toString() {
            return "Snapshot[" + lines.size() + " lines]";
        }
    }

    private final List<String> lines = new ArrayList<>();
    private int cursor = -1;

    public void append(String line) {
        lines.add(Objects.requireNonNull(line, "line"));
        cursor = lines.size() - 1;
    }

    public void replace(int index, String line) {
        Objects.checkIndex(index, lines.size());
        lines.set(index, Objects.requireNonNull(line, "line"));
        cursor = index;
    }

    public List<String> lines() {
        return List.copyOf(lines);
    }

    public int cursor() {
        return cursor;
    }

    public Snapshot save() {
        return new Snapshot(this, lines, cursor);
    }

    public void restore(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (snapshot.owner != this) {
            throw new IllegalArgumentException("snapshot belongs to a different editor");
        }
        lines.clear();
        lines.addAll(snapshot.lines);
        cursor = snapshot.cursor;
    }
}
