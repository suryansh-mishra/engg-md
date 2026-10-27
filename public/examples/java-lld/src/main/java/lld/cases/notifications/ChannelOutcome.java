package lld.cases.notifications;

/** Result for one channel: how many send attempts were made and, for a failure, why. */
public record ChannelOutcome(Channel channel, ChannelStatus status, int attempts, String error) {
    static ChannelOutcome pending(Channel channel) {
        return new ChannelOutcome(channel, ChannelStatus.PENDING, 0, null);
    }

    static ChannelOutcome skipped(Channel channel) {
        return new ChannelOutcome(channel, ChannelStatus.SKIPPED, 0, null);
    }

    static ChannelOutcome accepted(Channel channel, int attempts) {
        return new ChannelOutcome(channel, ChannelStatus.PROVIDER_ACCEPTED, attempts, null);
    }

    static ChannelOutcome failed(Channel channel, int attempts, String error) {
        return new ChannelOutcome(channel, ChannelStatus.FAILED, attempts, error);
    }
}
