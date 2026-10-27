package lld.m02.interfacesinheritanceanddynamicdispatch;

import java.util.Collection;

/**
 * BROKEN ON PURPOSE (fragile base class): counts additions by overriding both methods. Because
 * {@link SimpleBag#addAll} calls {@code add}, each item from {@code addAll} is counted twice.
 */
public final class InheritedCountingBag extends SimpleBag {

    private int additions;

    @Override
    public void add(String item) {
        additions++;
        super.add(item);
    }

    @Override
    public void addAll(Collection<String> newItems) {
        additions += newItems.size();
        super.addAll(newItems);
    }

    public int additions() {
        return additions;
    }
}
