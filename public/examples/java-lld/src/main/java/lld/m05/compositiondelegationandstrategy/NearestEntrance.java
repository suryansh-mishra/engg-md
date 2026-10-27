package lld.m05.compositiondelegationandstrategy;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Closest spot to the entrance wins; ties go to the lower id. Stateless. */
public final class NearestEntrance implements AllocationStrategy {
    private static final Comparator<Spot> ORDER =
            Comparator.comparingInt(Spot::distance).thenComparingInt(Spot::id);

    @Override
    public Optional<Spot> choose(List<Spot> candidates, Vehicle vehicle) {
        return candidates.stream().min(ORDER);
    }
}
