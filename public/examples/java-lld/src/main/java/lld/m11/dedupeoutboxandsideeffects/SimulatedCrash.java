package lld.m11.dedupeoutboxandsideeffects;

/** Stands in for the process dying at a precise line. Nothing after the throw point runs. */
public final class SimulatedCrash extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public SimulatedCrash(String point) {
        super("simulated crash at " + point);
    }
}
