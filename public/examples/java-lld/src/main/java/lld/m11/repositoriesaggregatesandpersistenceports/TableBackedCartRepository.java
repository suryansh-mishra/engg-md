package lld.m11.repositoriesaggregatesandpersistenceports;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Implementation 2: shapes the aggregate like relational rows (a cart table and a cart_line table with an
 * ordinal column), the way an SQL-backed adapter would. This is an in-memory simulation of row mapping, NOT a
 * database: it has no durability and no transactions. Its purpose is to prove the port can be satisfied by a
 * differently shaped store, and that "save replaces all lines" requires deleting rows the aggregate dropped.
 * Thread-safety: every method is synchronized on this instance.
 */
public final class TableBackedCartRepository implements CartRepository {

    private record LineRow(String cartId, int ordinal, String sku, int quantity) {
    }

    private final Set<String> cartTable = new HashSet<>();
    private final List<LineRow> lineTable = new ArrayList<>();

    @Override
    public synchronized Optional<Cart> findById(String id) {
        Objects.requireNonNull(id, "id");
        if (!cartTable.contains(id)) {
            return Optional.empty();
        }
        List<LineRow> rows = lineTable.stream().filter(r -> r.cartId().equals(id))
                .sorted(java.util.Comparator.comparingInt(LineRow::ordinal)).toList();
        return Optional.of(new Cart(id, rows.stream().map(r -> new CartLine(r.sku(), r.quantity())).toList()));
    }

    @Override
    public synchronized void save(Cart cart) {
        Objects.requireNonNull(cart, "cart");
        cartTable.add(cart.id());
        lineTable.removeIf(r -> r.cartId().equals(cart.id()));
        int ordinal = 0;
        for (CartLine line : cart.lines()) {
            lineTable.add(new LineRow(cart.id(), ordinal++, line.sku(), line.quantity()));
        }
    }

    @Override
    public synchronized boolean delete(String id) {
        Objects.requireNonNull(id, "id");
        lineTable.removeIf(r -> r.cartId().equals(id));
        return cartTable.remove(id);
    }

    /** Test hook: how many line rows exist across all carts (to detect orphan rows). */
    public synchronized int lineRowCount() {
        return lineTable.size();
    }
}
