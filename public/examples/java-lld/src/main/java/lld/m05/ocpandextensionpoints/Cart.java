package lld.m05.ocpandextensionpoints;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** A purchase: lines of (sku, quantity, unit price). Immutable. */
public record Cart(List<Item> items) {

    public record Item(String sku, int quantity, BigDecimal unitPrice) {
        public Item {
            Objects.requireNonNull(sku, "sku");
            Objects.requireNonNull(unitPrice, "unitPrice");
            if (sku.isBlank() || quantity <= 0 || unitPrice.signum() < 0) {
                throw new IllegalArgumentException("invalid item");
            }
        }

        public BigDecimal total() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity));
        }
    }

    public Cart {
        items = List.copyOf(items);
    }

    public BigDecimal subtotal() {
        return items.stream().map(Item::total).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
