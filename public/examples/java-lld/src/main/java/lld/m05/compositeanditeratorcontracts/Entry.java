package lld.m05.compositeanditeratorcontracts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Component: a named node with a size and at most one parent. Not thread-safe. */
public abstract sealed class Entry permits FileEntry, Folder {
    private final String name;
    Folder parent;

    Entry(String name) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank() || name.indexOf('/') >= 0) {
            throw new IllegalArgumentException("name must be non-blank and contain no '/': " + name);
        }
        this.name = name;
    }

    public final String name() {
        return name;
    }

    public final Folder parent() {
        return parent;
    }

    public abstract long size();

    abstract int height();

    public final String path() {
        List<String> parts = new ArrayList<>();
        for (Entry e = this; e != null; e = e.parent) {
            parts.add(e.name);
        }
        Collections.reverse(parts);
        return String.join("/", parts);
    }

    final int depth() {
        int d = 0;
        for (Entry e = parent; e != null; e = e.parent) {
            d++;
        }
        return d;
    }

    final Entry root() {
        Entry e = this;
        while (e.parent != null) {
            e = e.parent;
        }
        return e;
    }
}
