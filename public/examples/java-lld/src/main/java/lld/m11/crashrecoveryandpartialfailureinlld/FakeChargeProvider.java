package lld.m11.crashrecoveryandpartialfailureinlld;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Test double that honours idempotency keys. It counts real effects ({@link #chargeCount()}) separately from
 * calls ({@link #chargeCalls()}), and can accept a charge and then report an unknown outcome.
 */
public final class FakeChargeProvider implements ChargeProvider {

    private final Map<String, Long> charges = new HashMap<>();
    private final Map<String, Long> refunds = new HashMap<>();
    private int chargeCalls;
    private int chargesToFailAfterAccepting;
    private int refundsToFailAfterAccepting;

    public FakeChargeProvider(int chargesToFailAfterAccepting, int refundsToFailAfterAccepting) {
        this.chargesToFailAfterAccepting = chargesToFailAfterAccepting;
        this.refundsToFailAfterAccepting = refundsToFailAfterAccepting;
    }

    @Override
    public synchronized void charge(String key, long amount) {
        chargeCalls++;
        charges.putIfAbsent(key, amount);
        if (chargesToFailAfterAccepting > 0) {
            chargesToFailAfterAccepting--;
            throw new UnknownOutcomeException("timeout after provider accepted " + key);
        }
    }

    @Override
    public synchronized Optional<Long> lookup(String key) {
        return Optional.ofNullable(charges.get(key));
    }

    @Override
    public synchronized void refund(String key, long amount) {
        refunds.putIfAbsent(key, amount);
        if (refundsToFailAfterAccepting > 0) {
            refundsToFailAfterAccepting--;
            throw new UnknownOutcomeException("timeout after provider accepted refund " + key);
        }
    }

    public synchronized int chargeCount() {
        return charges.size();
    }

    public synchronized int chargeCalls() {
        return chargeCalls;
    }

    public synchronized int refundCount() {
        return refunds.size();
    }
}
