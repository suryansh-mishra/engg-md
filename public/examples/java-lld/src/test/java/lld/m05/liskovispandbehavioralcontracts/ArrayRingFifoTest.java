package lld.m05.liskovispandbehavioralcontracts;

class ArrayRingFifoTest extends FifoContractTest {
    @Override
    Fifo<String> create(int capacity) {
        return new ArrayRingFifo<>(capacity);
    }
}
