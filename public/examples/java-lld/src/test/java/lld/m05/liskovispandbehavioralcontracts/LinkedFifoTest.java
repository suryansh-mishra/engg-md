package lld.m05.liskovispandbehavioralcontracts;

class LinkedFifoTest extends FifoContractTest {
    @Override
    Fifo<String> create(int capacity) {
        return new LinkedFifo<>(capacity);
    }
}
