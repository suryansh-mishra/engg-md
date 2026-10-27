package lld.cases.vending;

import java.util.Optional;

/**
 * Decides which coins to hand back. Implementations are pure functions of their arguments.
 * The result must be a sub-multiset of {@code available} whose value is exactly {@code amount};
 * an empty {@link Optional} means no such multiset exists (or, for a heuristic, that it did not find one).
 */
public interface ChangeMaker {
    Optional<Coins> makeChange(long amount, Coins available);
}
