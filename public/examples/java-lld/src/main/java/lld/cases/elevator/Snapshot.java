package lld.cases.elevator;

import java.util.List;

/** Immutable picture of the whole system after one tick, safe to read from any thread. */
public record Snapshot(long tick, long served, List<CarSnapshot> cars) {
    public Snapshot {
        cars = List.copyOf(cars);
    }

    /** One car. {@code stops} lists floors with unserved requests in ascending order. */
    public record CarSnapshot(
            int car, int floor, CarMode mode, Direction heading, int doorTicksLeft, List<Integer> stops) {
        public CarSnapshot {
            stops = List.copyOf(stops);
        }
    }
}
