package lld.m02.valuesreferencesandtheheap;

import java.util.Arrays;

/**
 * The fix for {@link LeakyWindow}: copy on the way in and on the way out, so no outside
 * reference reaches the internal array. Immutable after construction; safe to share.
 */
public final class SafeWindow {

    private final int[] slots;

    public SafeWindow(int[] slots) {
        this.slots = slots.clone();
    }

    public int slot(int index) {
        return slots[index];
    }

    public int[] slots() {
        return slots.clone();
    }

    @Override
    public String toString() {
        return Arrays.toString(slots);
    }
}
