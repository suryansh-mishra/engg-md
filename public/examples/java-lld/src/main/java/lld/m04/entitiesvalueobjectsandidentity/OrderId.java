package lld.m04.entitiesvalueobjectsandidentity;

import java.util.Objects;

/** Typed identifier for an order. Same shape as {@link CustomerId} on purpose; different type, different meaning. */
public record OrderId(String value) {

    public OrderId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank() || !value.equals(value.strip())) {
            throw new IllegalArgumentException("order id must be non-blank without surrounding whitespace: '" + value + "'");
        }
    }
}
