package lld.cases.notifications;

/**
 * Called on a lane thread, outside every lock, after each channel outcome is recorded and its capacity released.
 * Use it for metrics and alerts so failures are visible, not only queryable. Implementations should not throw.
 */
@FunctionalInterface
public interface DispatchListener {
    DispatchListener NONE = (id, outcome) -> { };

    void onOutcome(String notificationId, ChannelOutcome outcome);
}
