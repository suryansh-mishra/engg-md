package lld.m06.failureatomicityandexceptionguarantees;

import java.util.Map;
import java.util.Objects;

/** Shared validate-before-mutate checks. Nothing here mutates anything. */
final class TransferRules {

    private TransferRules() {
    }

    static void check(Map<String, Long> balances, String from, String to, long amount) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be > 0 but was " + amount);
        }
        if (from.equals(to)) {
            throw new IllegalArgumentException("from and to must differ");
        }
        Long source = balances.get(from);
        Long target = balances.get(to);
        if (source == null || target == null) {
            throw new IllegalArgumentException("unknown account");
        }
        if (source < amount) {
            throw new IllegalStateException("insufficient funds in " + from);
        }
        Math.addExact(target, amount);
    }
}
