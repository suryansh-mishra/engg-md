package lld.m11.crashrecoveryandpartialfailureinlld;

/** The process dies here; nothing after the throw point runs, and in-memory state of the caller is gone. */
public final class SimulatedCrash extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public SimulatedCrash(String point) {
        super("simulated crash at " + point);
    }
}
