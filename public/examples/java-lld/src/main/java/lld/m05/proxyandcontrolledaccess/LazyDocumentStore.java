package lld.m05.proxyandcontrolledaccess;

import java.util.Objects;
import java.util.function.Supplier;

/** Virtual proxy: creates the real store on first use, once, and does not cache a failed creation. */
public final class LazyDocumentStore implements DocumentStore {
    private final Supplier<? extends DocumentStore> factory;
    private DocumentStore real;

    public LazyDocumentStore(Supplier<? extends DocumentStore> factory) {
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    private synchronized DocumentStore real() {
        if (real == null) {
            real = Objects.requireNonNull(factory.get(), "factory returned null");
        }
        return real;
    }

    @Override
    public String read(String id) throws MissingDocumentException {
        return real().read(id);
    }

    @Override
    public void write(String id, String text) {
        real().write(id, text);
    }
}
