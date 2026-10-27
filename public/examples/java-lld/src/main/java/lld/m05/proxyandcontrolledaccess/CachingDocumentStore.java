package lld.m05.proxyandcontrolledaccess;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Caching proxy with a size bound. Correct only while every writer goes through this proxy: a write made
 * directly on the real store is invisible here until the entry is evicted. Missing documents are not cached.
 */
public final class CachingDocumentStore implements DocumentStore {
    private final DocumentStore delegate;
    private final Map<String, String> cache;

    public CachingDocumentStore(DocumentStore delegate, int maxEntries) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be at least 1");
        }
        this.cache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > maxEntries;
            }
        };
    }

    @Override
    public synchronized String read(String id) throws MissingDocumentException {
        String hit = cache.get(id);
        if (hit != null) {
            return hit;
        }
        String text = delegate.read(id);
        cache.put(id, text);
        return text;
    }

    @Override
    public synchronized void write(String id, String text) {
        delegate.write(id, text);
        cache.remove(id);
    }
}
