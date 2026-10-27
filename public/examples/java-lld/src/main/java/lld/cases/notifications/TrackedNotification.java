package lld.cases.notifications;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/** Mutable record of one admitted notification. Guarded by its own monitor; workers update, anyone may snapshot. */
final class TrackedNotification {
    private final String id;
    private final Map<Channel, ChannelOutcome> outcomes = new EnumMap<>(Channel.class);
    private int pending;

    TrackedNotification(String id, Map<Channel, ChannelOutcome> skipped, Set<Channel> toSend) {
        this.id = id;
        outcomes.putAll(skipped);
        for (Channel channel : toSend) {
            outcomes.put(channel, ChannelOutcome.pending(channel));
        }
        this.pending = toSend.size();
    }

    synchronized void complete(ChannelOutcome outcome) {
        ChannelOutcome previous = outcomes.put(outcome.channel(), outcome);
        if (previous != null && previous.status() == ChannelStatus.PENDING) {
            pending--;
        }
    }

    synchronized boolean isTerminal() {
        return pending == 0;
    }

    synchronized NotificationStatus snapshot() {
        return NotificationStatus.of(id, outcomes);
    }
}
