package lld.m11.crashrecoveryandpartialfailureinlld;

/** Named point where a test may throw {@link SimulatedCrash} to stop the process at an exact line. */
@FunctionalInterface
public interface Crash {

    Crash NEVER = point -> { };

    void at(String point);
}
