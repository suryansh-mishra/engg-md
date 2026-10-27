package lld.m06.failureatomicityandexceptionguarantees;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Debit first, then credit, mutating in place. NO exception-safety guarantee: a failure between the two
 * steps destroys money and breaks the total-is-constant invariant. Kept only so tests can assert the
 * documented damage. Not thread-safe.
 */
public final class MutateInPlaceBank implements Bank {

    private final Map<String, Long> balances;
    private final Fault fault;

    public MutateInPlaceBank(Map<String, Long> opening, Fault fault) {
        this.balances = new HashMap<>(opening);
        this.fault = Objects.requireNonNull(fault, "fault");
    }

    @Override
    public void transfer(String from, String to, long amount) {
        TransferRules.check(balances, from, to, amount);
        balances.put(from, balances.get(from) - amount);
        fault.at("after-debit");
        balances.put(to, balances.get(to) + amount);
    }

    @Override
    public long balance(String account) {
        return balances.get(account);
    }

    @Override
    public long total() {
        return balances.values().stream().mapToLong(Long::longValue).sum();
    }

    @Override
    public Map<String, Long> snapshot() {
        return Map.copyOf(balances);
    }
}
