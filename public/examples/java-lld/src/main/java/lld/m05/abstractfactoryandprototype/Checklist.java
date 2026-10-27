package lld.m05.abstractfactoryandprototype;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A mutable checklist used as a prototype. {@link #copy()} is a deep copy: the new checklist owns its own
 * item list. Not thread safe; copy it before handing it to another thread.
 */
public final class Checklist {
    private String title;
    private final List<String> items;

    public Checklist(String title, List<String> items) {
        this.title = Objects.requireNonNull(title, "title");
        this.items = new ArrayList<>(items);
    }

    private Checklist(Checklist source) {
        this.title = source.title;
        this.items = new ArrayList<>(source.items);
    }

    public Checklist copy() {
        return new Checklist(this);
    }

    public String title() {
        return title;
    }

    public void retitle(String newTitle) {
        this.title = Objects.requireNonNull(newTitle, "title");
    }

    public void add(String item) {
        items.add(Objects.requireNonNull(item, "item"));
    }

    public List<String> items() {
        return List.copyOf(items);
    }
}
