package lld.m05.abstractfactoryandprototype.demo;

import java.util.ArrayList;
import java.util.List;

/** Anti-example: the "copy" shares the item list with the original, so the two checklists alias each other. */
public final class ShallowChecklist {
    private final List<String> items;

    public ShallowChecklist(List<String> items) {
        this.items = new ArrayList<>(items);
    }

    private ShallowChecklist(ShallowChecklist source, boolean unused) {
        this.items = source.items;
    }

    public ShallowChecklist copy() {
        return new ShallowChecklist(this, true);
    }

    public void add(String item) {
        items.add(item);
    }

    public List<String> items() {
        return List.copyOf(items);
    }
}
