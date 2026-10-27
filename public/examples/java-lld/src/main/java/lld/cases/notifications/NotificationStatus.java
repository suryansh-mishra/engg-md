package lld.cases.notifications;

import java.util.EnumMap;
import java.util.Map;

/** Immutable snapshot of one notification: per-channel outcomes plus a roll-up. */
public record NotificationStatus(String id, Map<Channel, ChannelOutcome> outcomes, AggregateStatus aggregate) {
    static NotificationStatus of(String id, Map<Channel, ChannelOutcome> outcomes) {
        int accepted = 0;
        int failed = 0;
        for (ChannelOutcome outcome : outcomes.values()) {
            switch (outcome.status()) {
                case PENDING -> {
                    return new NotificationStatus(id, copy(outcomes), AggregateStatus.IN_PROGRESS);
                }
                case PROVIDER_ACCEPTED -> accepted++;
                case FAILED -> failed++;
                case SKIPPED -> { }
            }
        }
        AggregateStatus aggregate = accepted > 0
                ? (failed == 0 ? AggregateStatus.ALL_ACCEPTED : AggregateStatus.PARTIAL)
                : (failed > 0 ? AggregateStatus.FAILED : AggregateStatus.NOTHING_SENT);
        return new NotificationStatus(id, copy(outcomes), aggregate);
    }

    private static Map<Channel, ChannelOutcome> copy(Map<Channel, ChannelOutcome> outcomes) {
        return Map.copyOf(new EnumMap<>(outcomes));
    }
}
