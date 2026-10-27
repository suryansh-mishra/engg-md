package lld.m06.failureatomicityandexceptionguarantees;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Strong guarantee inside one JVM: build the complete next state on a private copy, then publish it with a
 * single reference assignment. If anything throws before the assignment, the published state is untouched.
 * Methods are synchronized, so one transfer commits fully before the next begins.
 *
 * <p>This is NOT a database transaction: it does not survive a crash and it does not span other systems.
 */
public final class CopyThenCommitBank implements Bank {

    private Map<String, Long> published;
    private final Fault fault;

    public CopyThenCommitBank(Map<String, Long> opening, Fault fault) {
        this.published = Map.copyOf(opening);
        this.fault = Objects.requireNonNull(fault, "fault");
    }

    @Override
    public synchronized void transfer(String from, String to, long amount) {
        TransferRules.check(published, from, to, amount);
        Map<String, Long> next = new TreeMap<>(published);
        next.put(from, next.get(from) - amount);
        fault.at("after-debit");
        next.put(to, next.get(to) + amount);
        fault.at("before-commit");
        published = Map.copyOf(next);
    }

    /**
     * Basic guarantee only: applies transfers in order and stops at the first failure. Earlier transfers stay
     * applied (invariants hold, state differs from the original). Contrast with {@link #transferAllOrNothing}.
     */
    public synchronized void transferInOrderStoppingAtFirstFailure(List<Transfer> transfers) {
        for (Transfer t : transfers) {
            transfer(t.from(), t.to(), t.amount());
        }
    }

    /** Strong guarantee for a batch: simulate on a copy, publish once. */
    public synchronized void transferAllOrNothing(List<Transfer> transfers) {
        Map<String, Long> working = new TreeMap<>(published);
        for (Transfer t : transfers) {
            TransferRules.check(working, t.from(), t.to(), t.amount());
            working.put(t.from(), working.get(t.from()) - t.amount());
            working.put(t.to(), working.get(t.to()) + t.amount());
        }
        fault.at("before-batch-commit");
        published = Map.copyOf(working);
    }

    @Override
    public synchronized long balance(String account) {
        Long value = published.get(account);
        if (value == null) {
            throw new IllegalArgumentException("unknown account");
        }
        return value;
    }

    @Override
    public synchronized long total() {
        return published.values().stream().mapToLong(Long::longValue).sum();
    }

    @Override
    public synchronized Map<String, Long> snapshot() {
        return published;
    }

    public record Transfer(String from, String to, long amount) {
    }
}
