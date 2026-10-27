package lld.m05.compositiondelegationandstrategy;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * Spreads wear across spots. It holds a generator, so it has state and a lifecycle: a lambda
 * could not carry that cleanly. The generator is injected so tests can seed it.
 *
 * <p>Thread safety: as safe as the supplied generator; the lot serializes calls.
 */
public final class RandomSpot implements AllocationStrategy {
    private final RandomGenerator random;

    public RandomSpot(RandomGenerator random) {
        this.random = Objects.requireNonNull(random, "random");
    }

    @Override
    public Optional<Spot> choose(List<Spot> candidates, Vehicle vehicle) {
        return Optional.of(candidates.get(random.nextInt(candidates.size())));
    }
}
