package lld.m04.entitiesvalueobjectsandidentity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import lld.m04.entitiesvalueobjectsandidentity.demo.FieldEqualityCustomers.NameKeyedCustomer;
import lld.m04.entitiesvalueobjectsandidentity.demo.FieldEqualityCustomers.RecordCustomer;
import org.junit.jupiter.api.Test;

class IdentityTest {

    private static final Address HOME = new Address("1 Main St", "Pune", "411 001");

    @Test
    void valueObjectsAreEqualByNormalizedComponents() {
        assertEquals(HOME, new Address("  1 Main St ", "Pune", "411001"));
        assertEquals(HOME.hashCode(), new Address("1 Main St", "Pune", "411001").hashCode());
        assertNotEquals(HOME, new Address("2 Main St", "Pune", "411001"));
    }

    @Test
    void entityStaysTheSameEntityWhenAttributesChange() {
        Customer before = new Customer(new CustomerId("c-1"), "Asha", HOME);
        Set<Customer> seen = new HashSet<>(Set.of(before));

        before.rename("Asha K");
        before.moveTo(new Address("9 Hill Rd", "Goa", "403001"));

        assertTrue(seen.contains(before));
        assertEquals(before, new Customer(new CustomerId("c-1"), "someone else", HOME));
    }

    @Test
    void differentIdsAreDifferentEntitiesEvenWithIdenticalAttributes() {
        Customer a = new Customer(new CustomerId("c-1"), "Asha", HOME);
        Customer b = new Customer(new CustomerId("c-2"), "Asha", HOME);
        assertNotEquals(a, b);
    }

    @Test
    void typedIdsOfTheSameTextAreNotInterchangeable() {
        Object customer = new CustomerId("42");
        Object order = new OrderId("42");
        assertNotEquals(customer, order);
    }

    @Test
    void idsRejectBlankAndPaddedText() {
        assertThrows(IllegalArgumentException.class, () -> new CustomerId(" "));
        assertThrows(IllegalArgumentException.class, () -> new OrderId(" o-1"));
        assertThrows(NullPointerException.class, () -> new OrderId(null));
    }

    @Test
    void orderKeepsOnlyTheCustomerId() {
        Order order = new Order(new OrderId("o-1"), new CustomerId("c-1"));
        assertEquals(new CustomerId("c-1"), order.customerId());
    }

    @Test
    void equalityOverMutableNameLosesTheObjectInAHashSet() {
        NameKeyedCustomer customer = new NameKeyedCustomer("Asha");
        Set<NameKeyedCustomer> set = new HashSet<>();
        set.add(customer);

        customer.rename("Asha K");

        assertFalse(set.contains(customer), "same object, but it now hashes to a different bucket");
        assertEquals(1, set.size());
    }

    @Test
    void recordEqualityTreatsARenamedCustomerAsAnotherOne() {
        RecordCustomer original = new RecordCustomer("c-1", "Asha");
        RecordCustomer renamed = original.withName("Asha K");
        assertNotEquals(original, renamed);
        assertEquals(original.id(), renamed.id());
    }
}
