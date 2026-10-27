package lld.m04.entitiesvalueobjectsandidentity;

import java.util.Objects;

/** Entity that refers to its customer by typed id, so two parameters of different meaning cannot be swapped silently. */
public final class Order {

    private final OrderId id;
    private final CustomerId customerId;

    public Order(OrderId id, CustomerId customerId) {
        this.id = Objects.requireNonNull(id, "id");
        this.customerId = Objects.requireNonNull(customerId, "customerId");
    }

    public OrderId id() {
        return id;
    }

    public CustomerId customerId() {
        return customerId;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Order that && id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }
}
