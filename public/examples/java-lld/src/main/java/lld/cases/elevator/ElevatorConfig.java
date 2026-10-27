package lld.cases.elevator;

/**
 * Building and controller sizing. {@code inboxCapacity} bounds how many accepted-but-undispatched
 * requests may wait; {@code doorTicks} is how many ticks doors stay open per stop.
 */
public record ElevatorConfig(int floors, int cars, int inboxCapacity, int doorTicks) {
    public ElevatorConfig {
        if (floors < 2 || floors > 100) {
            throw new IllegalArgumentException("floors must be 2..100: " + floors);
        }
        if (cars < 1 || cars > 8) {
            throw new IllegalArgumentException("cars must be 1..8: " + cars);
        }
        if (inboxCapacity < 1 || inboxCapacity > 10_000) {
            throw new IllegalArgumentException("inboxCapacity must be 1..10000: " + inboxCapacity);
        }
        if (doorTicks < 1 || doorTicks > 20) {
            throw new IllegalArgumentException("doorTicks must be 1..20: " + doorTicks);
        }
    }
}
