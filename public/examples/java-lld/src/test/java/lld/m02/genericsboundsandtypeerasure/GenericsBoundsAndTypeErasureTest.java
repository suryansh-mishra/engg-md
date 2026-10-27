package lld.m02.genericsboundsandtypeerasure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class GenericsBoundsAndTypeErasureTest {

    private record Customer(String id, String name) implements Entity<String> {}

    @Test
    void typedRepositorySavesFindsAndDeletes() {
        Repository<String, Customer> repository = new InMemoryRepository<>();
        repository.save(new Customer("c1", "Asha"));
        repository.save(new Customer("c2", "Ben"));
        repository.save(new Customer("c1", "Asha K")); // replaces

        assertEquals(Optional.of(new Customer("c1", "Asha K")), repository.findById("c1"));
        assertEquals(2, repository.findAll().size());
        assertTrue(repository.deleteById("c2"));
        assertFalse(repository.deleteById("c2"));
        assertEquals(Optional.empty(), repository.findById("c2"));
    }

    @Test
    void findAllReturnsASnapshotNotTheInternalCollection() {
        InMemoryRepository<String, Customer> repository = new InMemoryRepository<>();
        repository.save(new Customer("c1", "Asha"));

        repository.findAll().clear();

        assertEquals(1, repository.findAll().size());
    }

    @Test
    void maxUsesTheComparableBound() {
        assertEquals("pear", GenericMethods.max(List.of("apple", "pear", "fig")));
        assertEquals(9, GenericMethods.max(List.of(3, 9, 4)));
        assertThrows(IllegalArgumentException.class, () -> GenericMethods.max(new ArrayList<String>()));
    }

    @Test
    void producerExtendsConsumerSuperAllowsIntegerIntoNumberList() {
        List<Integer> producer = List.of(1, 2, 3);
        List<Number> consumer = new ArrayList<>();
        List<Object> wider = new ArrayList<>();

        GenericMethods.copy(producer, consumer);
        GenericMethods.copy(producer, wider);

        assertEquals(List.of(1, 2, 3), consumer);
        assertEquals(List.of(1, 2, 3), wider);
        assertEquals(6.0, GenericMethods.sum(producer));
    }

    @Test
    void typeArgumentsAreErasedAtRunTime() {
        assertTrue(ErasureDemo.sameRuntimeClass());
    }

    @Test
    void heapPollutionFailsAtTheReadNotTheInsertion() {
        List<String> polluted = ErasureDemo.pollutedList();

        assertEquals(1, polluted.size()); // insertion of an Integer succeeded silently
        assertThrows(ClassCastException.class, () -> ErasureDemo.firstElement(polluted));
    }
}
