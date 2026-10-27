package lld.m01.counter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Shows the default "per-method" instance lifecycle: JUnit creates a new instance of this
 * class for every test method, so an instance field never carries state between tests.
 */
class InstanceLifecycleTest {

    private int constructedFor = 0;

    @Test
    void firstTestSeesAFreshInstance() {
        constructedFor++;

        assertEquals(1, constructedFor);
    }

    @Test
    void secondTestAlsoSeesAFreshInstance() {
        constructedFor++;

        assertEquals(1, constructedFor);
    }
}
