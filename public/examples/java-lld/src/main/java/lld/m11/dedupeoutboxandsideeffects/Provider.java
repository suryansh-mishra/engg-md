package lld.m11.dedupeoutboxandsideeffects;

/** An external system reached over a network. {@code idempotencyKey} is only useful if the provider honours it. */
public interface Provider {

    /** @throws UnknownOutcomeException when the call may or may not have taken effect */
    void send(String idempotencyKey, long amount);
}
