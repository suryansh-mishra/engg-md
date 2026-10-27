package lld.m03.queuesdequesandpriorityqueues;

import java.util.Arrays;
import java.util.NoSuchElementException;

/** A binary min-heap of ints stored in an array, to show the mechanism behind PriorityQueue. */
public final class IntMinHeap {

    private int[] data = new int[8];
    private int size;

    public void add(int value) {
        if (size == data.length) {
            data = Arrays.copyOf(data, size * 2);
        }
        int child = size++;
        while (child > 0) {
            int parent = (child - 1) / 2;
            if (data[parent] <= value) {
                break;
            }
            data[child] = data[parent]; // move the larger parent down; no swap needed
            child = parent;
        }
        data[child] = value;
    }

    public int peek() {
        if (size == 0) {
            throw new NoSuchElementException("empty heap");
        }
        return data[0];
    }

    public int poll() {
        int min = peek();
        int last = data[--size];
        if (size > 0) {
            int hole = 0;
            while (true) {
                int left = 2 * hole + 1;
                if (left >= size) {
                    break;
                }
                int smaller = left + 1 < size && data[left + 1] < data[left] ? left + 1 : left;
                if (data[smaller] >= last) {
                    break;
                }
                data[hole] = data[smaller];
                hole = smaller;
            }
            data[hole] = last;
        }
        return min;
    }

    public int size() {
        return size;
    }

    /** Checks the heap invariant: no child is smaller than its parent. */
    public boolean invariantHolds() {
        for (int i = 1; i < size; i++) {
            if (data[(i - 1) / 2] > data[i]) {
                return false;
            }
        }
        return true;
    }
}
