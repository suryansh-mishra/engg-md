package lld.m11.repositoriesaggregatesandpersistenceports;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Implementation 1: stores the immutable aggregate itself. Thread-safe via {@link ConcurrentHashMap}. */
public final class InMemoryCartRepository implements CartRepository {

    private final ConcurrentMap<String, Cart> carts = new ConcurrentHashMap<>();

    @Override
    public Optional<Cart> findById(String id) {
        return Optional.ofNullable(carts.get(Objects.requireNonNull(id, "id")));
    }

    @Override
    public void save(Cart cart) {
        carts.put(Objects.requireNonNull(cart, "cart").id(), cart);
    }

    @Override
    public boolean delete(String id) {
        return carts.remove(Objects.requireNonNull(id, "id")) != null;
    }
}
