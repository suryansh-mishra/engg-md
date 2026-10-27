package lld.m02.interfacesinheritanceanddynamicdispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class InterfacesInheritanceAndDynamicDispatchTest {

    @Test
    void sixCallsHaveTheDocumentedResults() {
        assertEquals(List.of(
                "Derived.who",
                "Base.over(String)",
                "Derived.over(Object)",
                "Base.field",
                "hello derived",
                "Base.kind"), DispatchTable.sixCalls());
    }

    @Test
    void staticMethodsAreChosenByTheNamedClassNotTheObject() {
        assertEquals("Derived.kind", Derived.kind());
        assertEquals("Base.kind", Base.kind());
    }

    @Test
    void inheritingAndOverridingBothMethodsDoubleCountsAddAll() {
        InheritedCountingBag bag = new InheritedCountingBag();

        bag.addAll(List.of("a", "b", "c"));

        assertEquals(3, bag.size());
        assertEquals(6, bag.additions()); // counted once in addAll and again in each add()
    }

    @Test
    void delegationCountsEachItemOnceWhateverTheWrappedClassDoes() {
        DelegatingCountingBag bag = new DelegatingCountingBag(new SimpleBag());

        bag.addAll(List.of("a", "b", "c"));
        bag.add("d");

        assertEquals(4, bag.size());
        assertEquals(4, bag.additions());
    }
}
