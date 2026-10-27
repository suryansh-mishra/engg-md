package lld.m02.genericsboundsandtypeerasure;

import java.util.List;
import java.util.Optional;

/**
 * A typed store. {@code ID} is the key type; {@code E} must be an entity whose id is of that
 * same {@code ID} type (a bound that mentions another type parameter).
 */
public interface Repository<ID, E extends Entity<ID>> {

    /** Inserts or replaces the entity stored under {@code entity.id()}. */
    void save(E entity);

    /** {@code Optional} is a container holding either one value or nothing. */
    Optional<E> findById(ID id);

    List<E> findAll();

    /** @return true if something was removed */
    boolean deleteById(ID id);
}
