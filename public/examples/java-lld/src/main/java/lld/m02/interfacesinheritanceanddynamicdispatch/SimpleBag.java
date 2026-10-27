package lld.m02.interfacesinheritanceanddynamicdispatch;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * A plain bag. Note the undocumented implementation detail: {@code addAll} calls {@code add}
 * for each item. A subclass that overrides both methods can depend on that detail without
 * anyone noticing. Not thread-safe.
 */
public class SimpleBag implements Bag {

    private final List<String> items = new ArrayList<>();

    @Override
    public void add(String item) {
        items.add(item);
    }

    @Override
    public void addAll(Collection<String> newItems) {
        for (String item : newItems) {
            add(item); // self-use: dispatches to a subclass's add()
        }
    }

    @Override
    public int size() {
        return items.size();
    }
}
