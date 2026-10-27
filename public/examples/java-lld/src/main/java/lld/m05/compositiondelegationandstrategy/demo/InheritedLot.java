package lld.m05.compositiondelegationandstrategy.demo;

import java.util.List;
import java.util.Optional;
import lld.m05.compositiondelegationandstrategy.Spot;
import lld.m05.compositiondelegationandstrategy.Vehicle;

/**
 * The inheritance version of the same variation: the strategy is a method every subclass
 * overrides. Each new axis (fee rule, clock, capacity) multiplies the subclasses, and the choice
 * is fixed when the class is chosen, so a test cannot reuse the same lot with another policy.
 */
public abstract class InheritedLot {
    private final List<Spot> spots;

    protected InheritedLot(List<Spot> spots) {
        this.spots = List.copyOf(spots);
    }

    protected abstract Optional<Spot> choose(List<Spot> free, Vehicle vehicle);

    public Optional<Spot> allocate(Vehicle vehicle) {
        List<Spot> fitting = spots.stream().filter(s -> s.fits(vehicle)).toList();
        return fitting.isEmpty() ? Optional.empty() : choose(fitting, vehicle);
    }

    public static final class Nearest extends InheritedLot {
        public Nearest(List<Spot> spots) {
            super(spots);
        }

        @Override
        protected Optional<Spot> choose(List<Spot> free, Vehicle vehicle) {
            return free.stream().min(java.util.Comparator.comparingInt(Spot::distance));
        }
    }

    public static final class SmallestFirst extends InheritedLot {
        public SmallestFirst(List<Spot> spots) {
            super(spots);
        }

        @Override
        protected Optional<Spot> choose(List<Spot> free, Vehicle vehicle) {
            return free.stream().min(java.util.Comparator.comparing(Spot::size).thenComparingInt(Spot::distance));
        }
    }
}
