package lld.m11.dedupeoutboxandsideeffects;

/** Named point where a test may throw {@link SimulatedCrash} or block to force an interleaving. */
@FunctionalInterface
public interface Crash {

    Crash NEVER = point -> { };

    void at(String point);
}
