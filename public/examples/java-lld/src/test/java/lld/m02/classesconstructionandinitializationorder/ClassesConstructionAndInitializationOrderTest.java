package lld.m02.classesconstructionandinitializationorder;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import lld.m02.classesconstructionandinitializationorder.EscapingSubscriber.Hub;
import org.junit.jupiter.api.Test;

class ClassesConstructionAndInitializationOrderTest {

    @Test
    void staticInitRunsOnceBaseFirstThenInstanceStepsRunBaseFirstForEachObject() {
        // Puppy, Dog and Animal are used by this test only, so their one-time static
        // initialization happens inside the first `new Puppy()` below.
        Trace.clear();
        new Puppy();
        List<String> first = Trace.events();

        Trace.clear();
        new Puppy();
        List<String> second = Trace.events();

        assertEquals(List.of(
                "Animal static init",
                "Dog static init",
                "Puppy static init",
                "Animal field initializer",
                "Animal instance init block",
                "Animal constructor body (legs=4)",
                "Dog field initializer",
                "Dog constructor body (breed=mixed)",
                "Puppy constructor body"), first);
        assertEquals(List.of(
                "Animal field initializer",
                "Animal instance init block",
                "Animal constructor body (legs=4)",
                "Dog field initializer",
                "Dog constructor body (breed=mixed)",
                "Puppy constructor body"), second);
    }

    @Test
    void overridableCallInConstructorObservesTheSubclassBeforeItsFieldsAreSet() {
        HalfBuiltChild child = new HalfBuiltChild("ready");

        assertEquals("child:null", child.summary()); // computed during super(): label was null
        assertEquals("child:ready", child.liveDescription());
    }

    @Test
    void computingOnDemandFromFullyBuiltStateRemovesTheProblem() {
        assertEquals("report:ready", new FixedReport("ready").summary());
    }

    @Test
    void thisEscapingFromAConstructorShowsAnUnassignedField() {
        Hub hub = new Hub();

        EscapingSubscriber broken = new EscapingSubscriber(hub, "alice");
        EscapingSubscriber fixed = EscapingSubscriber.createRegistered(hub, "bob");

        assertEquals(List.of("null"), broken.namesSeenDuringWelcome());
        assertEquals(List.of("bob"), fixed.namesSeenDuringWelcome());
        assertEquals(2, hub.size());
    }
}
