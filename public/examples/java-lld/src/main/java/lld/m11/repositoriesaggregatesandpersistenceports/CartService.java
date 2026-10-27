package lld.m11.repositoriesaggregatesandpersistenceports;

import java.util.Objects;

/** Application service written against the port only; it neither knows nor cares which implementation runs. */
public final class CartService {

    private final CartRepository carts;

    public CartService(CartRepository carts) {
        this.carts = Objects.requireNonNull(carts, "carts");
    }

    /** Load-modify-save of the whole aggregate. NOT atomic across concurrent callers: see conditional updates. */
    public Cart addItem(String cartId, String sku, int quantity) {
        Cart cart = carts.findById(cartId).orElseGet(() -> Cart.empty(cartId));
        Cart updated = cart.withItem(sku, quantity);
        carts.save(updated);
        return updated;
    }

    public Cart removeItem(String cartId, String sku) {
        Cart cart = carts.findById(cartId).orElseThrow(() -> new IllegalArgumentException("unknown cart: " + cartId));
        Cart updated = cart.withoutSku(sku);
        carts.save(updated);
        return updated;
    }
}
