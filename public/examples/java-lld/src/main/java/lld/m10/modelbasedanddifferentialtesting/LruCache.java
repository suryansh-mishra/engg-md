package lld.m10.modelbasedanddifferentialtesting;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * A fixed-capacity least-recently-used cache built from a hash map and a doubly linked list.
 *
 * <p>Invariants: {@code size() <= capacity}; the list holds exactly the keys in the map, ordered
 * from most to least recently used; both {@code get} (on a hit) and {@code put} count as a use;
 * inserting a new key into a full cache evicts the least recently used key. This is the
 * implementation under test; {@code NaiveLruModel} is the oracle.
 *
 * <p>Thread safety: NOT thread-safe.
 */
public final class LruCache {
    private static final class Node {
        final int key;
        int value;
        Node prev;
        Node next;

        Node(int key, int value) {
            this.key = key;
            this.value = value;
        }
    }

    private final int capacity;
    private final Map<Integer, Node> index = new HashMap<>();
    private final Node head = new Node(0, 0); // sentinel: head.next is most recently used
    private final Node tail = new Node(0, 0); // sentinel: tail.prev is least recently used

    public LruCache(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
        head.next = tail;
        tail.prev = head;
    }

    public Optional<Integer> get(int key) {
        Node node = index.get(key);
        if (node == null) {
            return Optional.empty();
        }
        touch(node);
        return Optional.of(node.value);
    }

    /** Returns the evicted key, if any. */
    public Optional<Integer> put(int key, int value) {
        Node existing = index.get(key);
        if (existing != null) {
            existing.value = value;
            touch(existing);
            return Optional.empty();
        }
        Optional<Integer> evicted = Optional.empty();
        if (index.size() == capacity) {
            Node eldest = tail.prev;
            unlink(eldest);
            index.remove(eldest.key);
            evicted = Optional.of(eldest.key);
        }
        Node node = new Node(key, value);
        index.put(key, node);
        linkFirst(node);
        return evicted;
    }

    public boolean remove(int key) {
        Node node = index.remove(key);
        if (node == null) {
            return false;
        }
        unlink(node);
        return true;
    }

    public int size() {
        return index.size();
    }

    private void touch(Node node) {
        unlink(node);
        linkFirst(node);
    }

    private void unlink(Node node) {
        node.prev.next = node.next;
        node.next.prev = node.prev;
    }

    private void linkFirst(Node node) {
        node.next = head.next;
        node.prev = head;
        head.next.prev = node;
        head.next = node;
    }
}
