package lld.m03.queuesdequesandpriorityqueues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.PriorityQueue;
import java.util.Random;
import org.junit.jupiter.api.Test;

class QueuesDequesAndPriorityQueuesTest {

    @Test
    void equalPrioritiesRunInSubmissionOrder() {
        TaskQueue queue = new TaskQueue();
        queue.submit("c", 2);
        queue.submit("a", 1);
        queue.submit("b", 1);
        queue.submit("d", 1);

        assertEquals("a", queue.poll());
        assertEquals("b", queue.poll());
        assertEquals("d", queue.poll());
        assertEquals("c", queue.poll());
        assertNull(queue.poll());
    }

    @Test
    void cancelledTasksAreSkippedWhenTheyReachTheHead() {
        TaskQueue queue = new TaskQueue();
        queue.submit("a", 1);
        queue.submit("b", 2);
        queue.submit("c", 3);

        assertTrue(queue.cancel("a"));
        assertFalse(queue.cancel("a")); // already cancelled
        assertFalse(queue.cancel("never-submitted"));
        assertEquals(2, queue.waiting());
        assertEquals("b", queue.poll());
        assertEquals("c", queue.poll());
        assertEquals(0, queue.waiting());
    }

    @Test
    void duplicateIdsAreRejected() {
        TaskQueue queue = new TaskQueue();
        queue.submit("a", 1);
        assertThrows(IllegalArgumentException.class, () -> queue.submit("a", 5));
    }

    @Test
    void ourHeapAgreesWithPriorityQueueOnRandomOperationsAndKeepsItsInvariant() {
        Random random = new Random(20240607L); // fixed seed: the same run every time
        IntMinHeap heap = new IntMinHeap();
        PriorityQueue<Integer> reference = new PriorityQueue<>();

        for (int step = 0; step < 5_000; step++) {
            if (reference.isEmpty() || random.nextInt(3) != 0) {
                int value = random.nextInt(1_000) - 500;
                heap.add(value);
                reference.add(value);
            } else {
                assertEquals(reference.poll(), heap.poll());
            }
            assertEquals(reference.size(), heap.size());
            assertTrue(heap.invariantHolds());
        }
        while (!reference.isEmpty()) {
            assertEquals(reference.poll(), heap.poll());
        }
        assertThrows(NoSuchElementException.class, heap::poll);
    }

    @Test
    void priorityQueueRemovesInOrderButIterationOrderIsNotSorted() {
        PriorityQueue<Integer> pq = new PriorityQueue<>(List.of(5, 1, 4, 2, 3));

        // The API says iteration order is unspecified; here we only assert what is guaranteed.
        List<Integer> removed = new ArrayList<>();
        while (!pq.isEmpty()) {
            removed.add(pq.poll());
        }
        assertEquals(List.of(1, 2, 3, 4, 5), removed);
    }

    @Test
    void arrayDequeWorksAsStackAndAsQueueAndRejectsNulls() {
        Deque<String> deque = new ArrayDeque<>();
        deque.addLast("a");
        deque.addLast("b");
        deque.addFirst("z");

        assertEquals(List.of("z", "a", "b"), List.copyOf(deque));
        assertEquals("z", deque.pollFirst());
        assertEquals("b", deque.pollLast());
        assertThrows(NullPointerException.class, () -> deque.addLast(null));
    }
}
