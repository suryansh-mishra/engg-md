package lld.m02.genericsboundsandtypeerasure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Map-backed repository that keeps insertion order. <strong>Not thread-safe</strong>:
 * confine to one thread or guard externally. The backing map is private and
 * {@link #findAll()} returns a snapshot.
 */
public final class InMemoryRepository<ID, E extends Entity<ID>> implements Repository<ID, E> {

    private final Map<ID, E> byId = new LinkedHashMap<>();

    @Override
    public void save(E entity) {
        Objects.requireNonNull(entity, "entity");
        byId.put(Objects.requireNonNull(entity.id(), "entity.id()"), entity);
    }

    @Override
    public Optional<E> findById(ID id) {
        return Optional.ofNullable(byId.get(id));
    }

    @Override
    public List<E> findAll() {
        return new ArrayList<>(byId.values());
    }

    @Override
    public boolean deleteById(ID id) {
        return byId.remove(id) != null;
    }
}
