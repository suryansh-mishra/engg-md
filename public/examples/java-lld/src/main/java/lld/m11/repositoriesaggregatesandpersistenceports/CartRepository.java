package lld.m11.repositoriesaggregatesandpersistenceports;

import java.util.Optional;

/**
 * Persistence port: the domain's view of storage, in domain terms. Whole aggregates in, whole aggregates out.
 * No query language, no connection, no checked storage exceptions, so the domain stays storage-agnostic.
 *
 * <p>Contract (enforced by {@code CartRepositoryContract}, which every implementation must pass):
 * {@code findById} returns an empty Optional for an unknown id; {@code save} inserts or fully replaces the
 * aggregate (lines removed from the cart disappear from storage); a loaded aggregate equals what was saved;
 * mutating nothing the caller holds can change stored state; arguments must be non-null. Implementations must be
 * thread-safe at the level of single calls; they do NOT provide cross-call atomicity (see conditional updates).
 */
public interface CartRepository {

    Optional<Cart> findById(String id);

    void save(Cart cart);

    /** @return true if a cart was removed */
    boolean delete(String id);
}
