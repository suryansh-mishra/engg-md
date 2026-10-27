package lld.m05.observerandeventlisteners;

import java.util.Objects;

/** Event carries the data listeners need, so they never have to call back into the publisher. */
public record StockChanged(String sku, int previous, int onHand) {
    public StockChanged {
        Objects.requireNonNull(sku, "sku");
    }
}
