package lld.m11.repositoriesaggregatesandpersistenceports;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Aggregate root. Invariants enforced here, so every repository can rely on them: at most {@value #MAX_LINES}
 * lines, one line per SKU, positive quantities. The value is immutable; "changing" a cart yields a new one,
 * which the repository then saves as a whole.
 */
public record Cart(String id, List<CartLine> lines) {

    public static final int MAX_LINES = 10;

    public Cart {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
        if (lines.size() > MAX_LINES) {
            throw new IllegalArgumentException("a cart holds at most " + MAX_LINES + " lines");
        }
        Set<String> seen = new HashSet<>();
        for (CartLine line : lines) {
            if (!seen.add(line.sku())) {
                throw new IllegalArgumentException("duplicate sku in cart: " + line.sku());
            }
        }
    }

    public static Cart empty(String id) {
        return new Cart(id, List.of());
    }

    /** Adds quantity to an existing line or appends a new one. */
    public Cart withItem(String sku, int quantity) {
        List<CartLine> next = new ArrayList<>();
        boolean merged = false;
        for (CartLine line : lines) {
            if (line.sku().equals(sku)) {
                next.add(new CartLine(sku, Math.addExact(line.quantity(), quantity)));
                merged = true;
            } else {
                next.add(line);
            }
        }
        if (!merged) {
            next.add(new CartLine(sku, quantity));
        }
        return new Cart(id, next);
    }

    public Cart withoutSku(String sku) {
        return new Cart(id, lines.stream().filter(l -> !l.sku().equals(sku)).toList());
    }
}
