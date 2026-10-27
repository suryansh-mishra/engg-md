package lld.cases.expenses;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A fixed set of members, an append-only log of expenses and settlements, and balances derived from that log.
 *
 * <p>Single currency, amounts in minor units. Net balance of a member = paid - owed + settlements paid - settlements
 * received; positive means the group owes them. Because every expense and every transfer moves equal amounts in and
 * out, the balances always sum to zero.
 *
 * <p>Thread safety: thread-safe. One lock guards the log; balances are recomputed from the log on demand (O(log size)),
 * which keeps a single source of truth at the price of read cost. Greedy settlement suggestions are correct (they zero
 * every balance) but make no claim of using the fewest transfers.
 */
public final class ExpenseGroup {
    private final Set<String> members;
    private final ReentrantLock lock = new ReentrantLock();
    private final List<Expense> expenses = new ArrayList<>();
    private final List<Transfer> settlements = new ArrayList<>();
    private final Runnable afterAppendHook;
    private long nextId = 1;

    public ExpenseGroup(Set<String> members) {
        this(members, () -> { });
    }

    /** Test seam: {@code afterAppendHook} runs while the group lock is held, right after an expense is logged. */
    ExpenseGroup(Set<String> members, Runnable afterAppendHook) {
        this.afterAppendHook = Objects.requireNonNull(afterAppendHook, "afterAppendHook");
        if (members.isEmpty()) {
            throw new IllegalArgumentException("a group needs at least one member");
        }
        for (String member : members) {
            if (member == null || member.isBlank()) {
                throw new IllegalArgumentException("member ids must be non-blank");
            }
        }
        this.members = Set.copyOf(members);
    }

    public Set<String> members() {
        return new TreeSet<>(members);
    }

    /** Records an expense after validating payer, participants and conservation. All or nothing. */
    public Expense addExpense(String payer, long total, SplitStrategy strategy, String description) {
        requireMember(payer);
        Objects.requireNonNull(strategy, "strategy");
        Map<String, Long> shares = strategy.allocate(total);
        shares.keySet().forEach(this::requireMember);
        lock.lock();
        try {
            Expense expense = new Expense(nextId++, payer, total, shares, description);
            expenses.add(expense);
            afterAppendHook.run();
            return expense;
        } finally {
            lock.unlock();
        }
    }

    /** Records that {@code from} paid {@code to}. Overpaying is allowed; it simply flips the sign of a balance. */
    public void settle(String from, String to, long amount) {
        requireMember(from);
        requireMember(to);
        Transfer transfer = new Transfer(from, to, amount);
        lock.lock();
        try {
            settlements.add(transfer);
        } finally {
            lock.unlock();
        }
    }

    /** Net balance per member in ascending id order. The values always sum to zero. */
    public Map<String, Long> balances() {
        lock.lock();
        try {
            Map<String, Long> net = new TreeMap<>();
            members.forEach(member -> net.put(member, 0L));
            for (Expense expense : expenses) {
                net.merge(expense.payer(), expense.total(), Math::addExact);
                expense.shares().forEach((member, share) -> net.merge(member, share, (a, b) -> Math.subtractExact(a, b)));
            }
            for (Transfer transfer : settlements) {
                net.merge(transfer.from(), transfer.amount(), Math::addExact);
                net.merge(transfer.to(), transfer.amount(), (a, b) -> Math.subtractExact(a, b));
            }
            return net;
        } finally {
            lock.unlock();
        }
    }

    public List<Expense> expenses() {
        lock.lock();
        try {
            return List.copyOf(expenses);
        } finally {
            lock.unlock();
        }
    }

    public List<Transfer> settlements() {
        lock.lock();
        try {
            return List.copyOf(settlements);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Greedy plan that, if every transfer is performed, leaves all balances at zero: repeatedly the largest debtor pays
     * the largest creditor. Each step clears at least one member, so there are at most (members - 1) transfers. Not
     * claimed to be minimal.
     */
    public List<Transfer> suggestSettlements() {
        record Position(String member, long amount) { }
        Comparator<Position> largestFirst = Comparator.comparingLong(Position::amount).reversed()
                .thenComparing(Position::member);
        PriorityQueue<Position> debtors = new PriorityQueue<>(largestFirst);
        PriorityQueue<Position> creditors = new PriorityQueue<>(largestFirst);
        balances().forEach((member, net) -> {
            if (net < 0) {
                debtors.add(new Position(member, -net));
            } else if (net > 0) {
                creditors.add(new Position(member, net));
            }
        });
        List<Transfer> plan = new ArrayList<>();
        while (!debtors.isEmpty() && !creditors.isEmpty()) {
            Position debtor = debtors.poll();
            Position creditor = creditors.poll();
            long amount = Math.min(debtor.amount(), creditor.amount());
            plan.add(new Transfer(debtor.member(), creditor.member(), amount));
            if (debtor.amount() > amount) {
                debtors.add(new Position(debtor.member(), debtor.amount() - amount));
            }
            if (creditor.amount() > amount) {
                creditors.add(new Position(creditor.member(), creditor.amount() - amount));
            }
        }
        return plan;
    }

    private void requireMember(String id) {
        if (id == null || !members.contains(id)) {
            throw new IllegalArgumentException("not a member of this group: " + id);
        }
    }
}
