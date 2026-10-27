package lld.m05.compositiondelegationandstrategy;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Smallest adequate spot wins, so large spots stay free for large vehicles; ties by distance, id. */
public final class BestFit implements AllocationStrategy {
    private static final Comparator<Spot> ORDER = Comparator.comparing(Spot::size)
            .thenComparingInt(Spot::distance)
            .thenComparingInt(Spot::id);

    @Override
    public Optional<Spot> choose(List<Spot> candidates, Vehicle vehicle) {
        return candidates.stream().min(ORDER);
    }
}
