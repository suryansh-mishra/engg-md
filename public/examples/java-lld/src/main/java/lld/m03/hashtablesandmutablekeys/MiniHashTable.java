package lld.m03.hashtablesandmutablekeys;

import java.util.Objects;

/**
 * An educational separate-chaining hash table, deliberately small enough to read in one sitting.
 * It mirrors the structure the JDK's {@code HashMap} documents: a power-of-two bucket array, a
 * bucket index taken from the hash, an {@code equals} probe inside the bucket, a load factor and
 * a doubling resize. It is not a replacement for {@code HashMap}.
 *
 * <p><strong>Not thread-safe.</strong> Null keys are rejected to keep the example short.
 */
public final class MiniHashTable<K, V> {

    private static final int INITIAL_BUCKETS = 16;
    private static final double LOAD_FACTOR = 0.75;

    private static final class Node<K, V> {
        final K key;
        final int hash;
        V value;
        Node<K, V> next;

        Node(K key, int hash, V value, Node<K, V> next) {
            this.key = key;
            this.hash = hash;
            this.value = value;
            this.next = next;
        }
    }

    private Node<K, V>[] buckets = newArray(INITIAL_BUCKETS);
    private int size;
    private long rehashMoves;

    @SuppressWarnings("unchecked")
    private static <K, V> Node<K, V>[] newArray(int length) {
        return (Node<K, V>[]) new Node[length]; // generic arrays cannot be created directly
    }

    private static int spread(Object key) {
        int h = key.hashCode();
        return h ^ (h >>> 16); // mix high bits into low bits, which choose the bucket
    }

    private static int indexFor(int hash, int bucketCount) {
        return hash & (bucketCount - 1); // bucketCount is a power of two
    }

    /** @return the previous value, or {@code null} if the key was absent */
    public V put(K key, V value) {
        Objects.requireNonNull(key, "key");
        int hash = spread(key);
        int index = indexFor(hash, buckets.length);
        for (Node<K, V> node = buckets[index]; node != null; node = node.next) {
            if (node.hash == hash && node.key.equals(key)) {
                V previous = node.value;
                node.value = value;
                return previous;
            }
        }
        buckets[index] = new Node<>(key, hash, value, buckets[index]);
        size++;
        if (size > buckets.length * LOAD_FACTOR) {
            resize();
        }
        return null;
    }

    public V get(Object key) {
        Node<K, V> node = find(key);
        return node == null ? null : node.value;
    }

    public boolean containsKey(Object key) {
        return find(key) != null;
    }

    private Node<K, V> find(Object key) {
        Objects.requireNonNull(key, "key");
        int hash = spread(key);
        for (Node<K, V> node = buckets[indexFor(hash, buckets.length)]; node != null; node = node.next) {
            if (node.hash == hash && node.key.equals(key)) { // cheap hash check first, equals second
                return node;
            }
        }
        return null;
    }

    public V remove(Object key) {
        Objects.requireNonNull(key, "key");
        int hash = spread(key);
        int index = indexFor(hash, buckets.length);
        Node<K, V> previous = null;
        for (Node<K, V> node = buckets[index]; node != null; previous = node, node = node.next) {
            if (node.hash == hash && node.key.equals(key)) {
                if (previous == null) {
                    buckets[index] = node.next;
                } else {
                    previous.next = node.next;
                }
                size--;
                return node.value;
            }
        }
        return null;
    }

    private void resize() {
        Node<K, V>[] old = buckets;
        Node<K, V>[] bigger = newArray(old.length * 2);
        for (Node<K, V> head : old) {
            for (Node<K, V> node = head; node != null; ) {
                Node<K, V> next = node.next;
                int index = indexFor(node.hash, bigger.length); // stored hash: no hashCode() call
                node.next = bigger[index];
                bigger[index] = node;
                rehashMoves++;
                node = next;
            }
        }
        buckets = bigger;
    }

    public int size() {
        return size;
    }

    public int bucketCount() {
        return buckets.length;
    }

    /** Total nodes moved by all resizes so far; the basis of the amortized-cost argument. */
    public long rehashMoves() {
        return rehashMoves;
    }

    public int longestChain() {
        int longest = 0;
        for (Node<K, V> head : buckets) {
            int length = 0;
            for (Node<K, V> node = head; node != null; node = node.next) {
                length++;
            }
            longest = Math.max(longest, length);
        }
        return longest;
    }
}
