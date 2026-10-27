package lld.m11.crashrecoveryandpartialfailureinlld.demo;

import java.util.HashSet;
import java.util.Set;
import lld.m11.crashrecoveryandpartialfailureinlld.ChargeProvider;
import lld.m11.crashrecoveryandpartialfailureinlld.Crash;

/**
 * BROKEN ON PURPOSE. Nothing durable is written before the provider call and every attempt invents a new key,
 * so after a crash the process cannot know a charge happened and a retry charges again.
 */
public final class NaiveFlow {

    private final ChargeProvider provider;
    private final Set<String> recorded = new HashSet<>();
    private int attempt;

    public NaiveFlow(ChargeProvider provider) {
        this.provider = provider;
    }

    public void pay(String orderId, long amount, Crash crash) {
        provider.charge(orderId + "-attempt-" + (++attempt), amount);
        crash.at("after-provider-before-record");
        recorded.add(orderId);
    }

    public boolean recorded(String orderId) {
        return recorded.contains(orderId);
    }
}
