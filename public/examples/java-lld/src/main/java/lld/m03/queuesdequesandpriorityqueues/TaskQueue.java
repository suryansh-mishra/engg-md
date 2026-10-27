package lld.m03.queuesdequesandpriorityqueues;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * A priority task queue with deterministic ties and lazy cancellation. Lower priority number
 * runs first; tasks of equal priority run in submission order, enforced by a sequence number
 * because {@code PriorityQueue} makes no promise about equal elements.
 *
 * <p>Cancellation is lazy: removing from the middle of a heap is O(n), so cancelled ids are
 * remembered and skipped when they reach the head. Not thread-safe.
 */
public final class TaskQueue {

    private record Item(String id, int priority, long sequence) {}

    private final PriorityQueue<Item> heap = new PriorityQueue<>(
            Comparator.comparingInt(Item::priority).thenComparingLong(Item::sequence));
    private final Set<String> live = new HashSet<>();
    private long nextSequence;

    public void submit(String id, int priority) {
        Objects.requireNonNull(id, "id");
        if (!live.add(id)) {
            throw new IllegalArgumentException("duplicate id: " + id);
        }
        heap.add(new Item(id, priority, nextSequence++));
    }

    /** @return true if the task was waiting and is now cancelled */
    public boolean cancel(String id) {
        return live.remove(id);
    }

    /** @return the next live task id, or {@code null} when none is waiting */
    public String poll() {
        Item item;
        while ((item = heap.poll()) != null) {
            if (live.remove(item.id())) {
                return item.id();
            }
        }
        return null;
    }

    public int waiting() {
        return live.size();
    }
}
