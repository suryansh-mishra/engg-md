package lld.m04.entitiesvalueobjectsandidentity;

import java.util.Objects;

/** Typed identifier. Equal ids mean the same customer; the compiler stops it being used as an {@link OrderId}. */
public record CustomerId(String value) {

    public CustomerId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank() || !value.equals(value.strip())) {
            throw new IllegalArgumentException("customer id must be non-blank without surrounding whitespace: '" + value + "'");
        }
    }
}
