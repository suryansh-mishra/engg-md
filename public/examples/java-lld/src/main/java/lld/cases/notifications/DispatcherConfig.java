package lld.cases.notifications;

/**
 * Sizing. Each channel lane admits at most {@code workersPerChannel + queuePerChannel} unfinished sends; the dedupe
 * table tracks at most {@code maxTrackedIds} notifications.
 */
public record DispatcherConfig(int workersPerChannel, int queuePerChannel, int maxTrackedIds, RetryPolicy retry) {
    public DispatcherConfig {
        if (workersPerChannel < 1 || queuePerChannel < 0 || maxTrackedIds < 1) {
            throw new IllegalArgumentException("workers >= 1, queue >= 0, maxTrackedIds >= 1 required");
        }
    }
}
