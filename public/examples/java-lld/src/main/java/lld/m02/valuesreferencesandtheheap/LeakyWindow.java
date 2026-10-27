package lld.m02.valuesreferencesandtheheap;

/**
 * BROKEN ON PURPOSE (demonstration): the constructor stores the caller's array.
 * The caller and this object now alias one array, so a later edit by the caller changes
 * the "private" state here. Not thread-safe.
 */
public final class LeakyWindow {

    private final int[] slots;

    public LeakyWindow(int[] slots) {
        this.slots = slots;
    }

    public int slot(int index) {
        return slots[index];
    }
}
