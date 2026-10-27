package lld.m02.valuesreferencesandtheheap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ValuesReferencesAndTheHeapTest {

    @Test
    void primitiveArgumentIsCopiedSoTheCallerNeverSeesTheChange() {
        int n = 5;

        int result = ArgumentPassing.incrementCopy(n);

        assertEquals(6, result);
        assertEquals(5, n);
    }

    @Test
    void rebindingAParameterDoesNotChangeTheCallersReference() {
        int[] mine = {1, 2, 3};

        ArgumentPassing.rebind(mine);

        assertArrayEquals(new int[] {1, 2, 3}, mine);
    }

    @Test
    void mutatingThroughTheCopiedReferenceChangesTheSharedObject() {
        int[] mine = {1, 2, 3};

        ArgumentPassing.mutateThroughReference(mine);

        assertArrayEquals(new int[] {99, 2, 3}, mine);
    }

    @Test
    void doubleEqualsComparesIdentityNotContents() {
        int[] a = {1};
        int[] b = {1};

        assertFalse(ArgumentPassing.sameObject(a, b));
        assertTrue(ArgumentPassing.sameObject(a, a));
    }

    @Test
    void aliasingBugCallerEditChangesTheLeakyWindow() {
        int[] callerArray = {10, 20};
        LeakyWindow window = new LeakyWindow(callerArray);

        callerArray[0] = -1; // the caller edits its own array...

        assertEquals(-1, window.slot(0)); // ...and the window's "private" state changed
    }

    @Test
    void copyingOnTheWayInAndOutFixesTheAliasing() {
        int[] callerArray = {10, 20};
        SafeWindow window = new SafeWindow(callerArray);

        callerArray[0] = -1;
        int[] exposed = window.slots();
        exposed[1] = -2;

        assertEquals(10, window.slot(0));
        assertEquals(20, window.slot(1));
        assertNotSame(exposed, window.slots());
    }
}
