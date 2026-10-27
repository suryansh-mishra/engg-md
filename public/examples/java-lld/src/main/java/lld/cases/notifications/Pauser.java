package lld.cases.notifications;

import java.util.concurrent.TimeUnit;

/** Port for the backoff pause, so tests can record delays instead of waiting them out. */
@FunctionalInterface
public interface Pauser {
    void pause(long nanos) throws InterruptedException;

    static Pauser system() {
        return nanos -> TimeUnit.NANOSECONDS.sleep(nanos);
    }
}
