package lld.cases.elevator;

/** What a {@link Dispatcher} may know about one car. Immutable. */
public record CarView(int car, int floor, CarMode mode, Direction heading, int pendingStops) {
}
