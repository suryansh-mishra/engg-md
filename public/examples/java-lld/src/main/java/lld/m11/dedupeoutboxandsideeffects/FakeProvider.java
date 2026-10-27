package lld.m11.dedupeoutboxandsideeffects;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Test double for an external provider. It records every attempt and every real effect separately, so tests can
 * say "two attempts, one effect" or "two attempts, two effects". When {@code honourKey} is true it behaves like a
 * provider with idempotency keys; when false it acts on every call. It can accept a call and then throw, which is
 * how a lost response looks to the caller.
 */
public final class FakeProvider implements Provider {

    private final boolean honourKey;
    private int acceptThenFail;
    private int attempts;
    private final List<String> effects = new ArrayList<>();
    private final Set<String> effectKeys = new HashSet<>();

    public FakeProvider(boolean honourKey, int acceptThenFail) {
        this.honourKey = honourKey;
        this.acceptThenFail = acceptThenFail;
    }

    @Override
    public synchronized void send(String idempotencyKey, long amount) {
        attempts++;
        if (!(honourKey && effectKeys.contains(idempotencyKey))) {
            effects.add(idempotencyKey);
            effectKeys.add(idempotencyKey);
        }
        if (acceptThenFail > 0) {
            acceptThenFail--;
            throw new UnknownOutcomeException("connection reset after the provider processed " + idempotencyKey);
        }
    }

    public synchronized int attempts() {
        return attempts;
    }

    public synchronized int effectCount() {
        return effects.size();
    }
}
