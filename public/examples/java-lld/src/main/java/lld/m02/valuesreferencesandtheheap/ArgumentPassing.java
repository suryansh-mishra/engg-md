package lld.m02.valuesreferencesandtheheap;

/**
 * Demonstrates that Java always copies the argument: a primitive's value, or a reference's
 * value (the address of an object, never the object itself).
 *
 * <p>Stateless; thread-safe.
 */
public final class ArgumentPassing {

    private ArgumentPassing() {}

    /** Changes only the method's own copy of {@code n}. */
    public static int incrementCopy(int n) {
        n++;
        return n;
    }

    /** Rebinding the parameter changes the callee's copy of the reference, not the caller's. */
    public static void rebind(int[] values) {
        values = new int[] {9, 9, 9};
        values[0] = 100; // touches the new array only
    }

    /** Following the copied reference reaches the caller's object. */
    public static void mutateThroughReference(int[] values) {
        values[0] = 99;
    }

    /** {@code ==} on references asks "same object?", not "same contents?". */
    public static boolean sameObject(Object left, Object right) {
        return left == right;
    }
}
