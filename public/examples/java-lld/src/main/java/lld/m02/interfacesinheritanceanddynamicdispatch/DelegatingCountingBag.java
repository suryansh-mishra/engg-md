package lld.m02.interfacesinheritanceanddynamicdispatch;

import java.util.Collection;

/**
 * The same feature by delegation: holds a {@link Bag} and forwards to it. It does not depend on
 * how the wrapped bag implements {@code addAll}. Not thread-safe.
 */
public final class DelegatingCountingBag implements Bag {

    private final Bag delegate;
    private int additions;

    public DelegatingCountingBag(Bag delegate) {
        this.delegate = java.util.Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public void add(String item) {
        additions++;
        delegate.add(item);
    }

    @Override
    public void addAll(Collection<String> items) {
        additions += items.size();
        delegate.addAll(items);
    }

    @Override
    public int size() {
        return delegate.size();
    }

    public int additions() {
        return additions;
    }
}
