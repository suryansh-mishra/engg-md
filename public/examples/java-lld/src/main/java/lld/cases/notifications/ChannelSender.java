package lld.cases.notifications;

/**
 * Port to one provider. Returning normally means only that the provider ACCEPTED the request; it does not mean the
 * message reached the person. Throwing means the outcome is a failure the caller can see; a retryable
 * {@link SendException} may mean the provider never saw the request or saw it and the reply was lost - the caller
 * cannot tell which, which is why the idempotency key exists.
 */
@FunctionalInterface
public interface ChannelSender {
    void send(Message message) throws SendException;
}
