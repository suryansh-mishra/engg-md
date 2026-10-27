package lld.m05.liskovispandbehavioralcontracts;

import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** Inherit this, supply a factory, and every contract check runs against your implementation. */
abstract class FifoContractTest {

    abstract Fifo<String> create(int capacity);

    @TestFactory
    Stream<DynamicTest> contract() {
        return FifoContract.CHECKS.entrySet().stream()
                .map(entry -> DynamicTest.dynamicTest(entry.getKey(), () -> entry.getValue().accept(this::create)));
    }
}
