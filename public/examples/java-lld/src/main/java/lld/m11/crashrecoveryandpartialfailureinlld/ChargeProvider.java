package lld.m11.crashrecoveryandpartialfailureinlld;

import java.util.Optional;

/** An external payment provider that supports idempotency keys and a way to look a key up afterwards. */
public interface ChargeProvider {

    /** Same key, same effect: a repeated key must not charge again. May throw {@link UnknownOutcomeException}. */
    void charge(String key, long amount);

    /** @return the charged amount when the provider has an effect recorded for this key */
    Optional<Long> lookup(String key);

    void refund(String key, long amount);
}
