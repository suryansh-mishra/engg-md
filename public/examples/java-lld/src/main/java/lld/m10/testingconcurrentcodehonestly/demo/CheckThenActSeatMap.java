package lld.m10.testingconcurrentcodehonestly.demo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import lld.m10.testingconcurrentcodehonestly.SeatMap;

/**
 * Broken on purpose: check-then-act across two individually thread-safe map calls. The map is a
 * {@link ConcurrentHashMap}, so there is no data race on its internals; the bug is a race
 * condition in the compound action. {@code betweenCheckAndAct} is a test hook that lets a test
 * place a second booking exactly inside the window; production code would pass a no-op.
 */
public final class CheckThenActSeatMap implements SeatMap {
    private final ConcurrentMap<Integer, String> owners = new ConcurrentHashMap<>();
    private final Runnable betweenCheckAndAct;

    public CheckThenActSeatMap(Runnable betweenCheckAndAct) {
        this.betweenCheckAndAct = betweenCheckAndAct;
    }

    @Override
    public boolean book(int seat, String customer) {
        if (owners.containsKey(seat)) {
            return false;
        }
        betweenCheckAndAct.run();
        owners.put(seat, customer);
        return true;
    }

    @Override
    public String ownerOf(int seat) {
        return owners.get(seat);
    }
}
