package lld.m10.modelbasedanddifferentialtesting;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The oracle: obviously-correct, slow LRU semantics on an {@link ArrayList} of entries ordered
 * from least to most recently used. Every operation is a linear scan; there is no structure to
 * get wrong, which is the point of a model.
 *
 * <p>Thread safety: NOT thread-safe.
 */
public final class NaiveLruModel {
    private record Entry(int key, int value) {}

    private final int capacity;
    private final List<Entry> entries = new ArrayList<>(); // index 0 = least recently used

    public NaiveLruModel(int capacity) {
        this.capacity = capacity;
    }

    public Optional<Integer> get(int key) {
        int at = find(key);
        if (at < 0) {
            return Optional.empty();
        }
        Entry entry = entries.remove(at);
        entries.add(entry);
        return Optional.of(entry.value());
    }

    public Optional<Integer> put(int key, int value) {
        int at = find(key);
        if (at >= 0) {
            entries.remove(at);
            entries.add(new Entry(key, value));
            return Optional.empty();
        }
        Optional<Integer> evicted = Optional.empty();
        if (entries.size() == capacity) {
            evicted = Optional.of(entries.remove(0).key());
        }
        entries.add(new Entry(key, value));
        return evicted;
    }

    public boolean remove(int key) {
        int at = find(key);
        if (at < 0) {
            return false;
        }
        entries.remove(at);
        return true;
    }

    public int size() {
        return entries.size();
    }

    private int find(int key) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).key() == key) {
                return i;
            }
        }
        return -1;
    }
}
