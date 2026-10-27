package lld.m11.repositoriesaggregatesandpersistenceports;

import java.util.Objects;

/** One line inside a {@link Cart}; only reachable through the aggregate root. */
public record CartLine(String sku, int quantity) {

    public CartLine {
        Objects.requireNonNull(sku, "sku");
        if (sku.isBlank()) {
            throw new IllegalArgumentException("sku must not be blank");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be > 0 but was " + quantity);
        }
    }
}
