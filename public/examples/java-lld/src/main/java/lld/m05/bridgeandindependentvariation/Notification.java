package lld.m05.bridgeandindependentvariation;

import java.util.Objects;

/** The abstraction: decides what to say, and delegates how to send it to the Channel it was linked with. */
public abstract class Notification {
    private final Channel channel;

    protected Notification(Channel channel) {
        this.channel = Objects.requireNonNull(channel, "channel");
    }

    public final Delivery send(String recipient) {
        return channel.deliver(new Message(recipient, subject(), body()));
    }

    protected abstract String subject();

    protected abstract String body();
}
