package lld.cases.elevator;

import java.util.List;

/** Chooses which car answers a hall call. Implementations must be pure and deterministic. */
public interface Dispatcher {
    /** Returns the {@code car} number of one entry of {@code cars}. */
    int choose(Request.HallCall call, List<CarView> cars);
}
