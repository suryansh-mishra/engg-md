package lld.cases.library;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Facade over two kinds of aggregate: one {@link TitleRecord} per title (copies, loans, hold queue)
 * and one {@link MemberAccount} per member (loan count, assessed fines).
 *
 * <p>Thread safety: every public method is safe to call from any thread. Each aggregate has its own
 * monitor and no thread ever holds two monitors at once, so there is no lock order to get wrong. The
 * member-limit invariant spans both kinds of aggregate; it is kept by claiming a slot on the account
 * first and releasing it if the title rejects. A concurrent request may therefore be rejected with
 * {@code LIMIT_REACHED} while another request's claim is still pending, but the limit is never exceeded.
 */
public final class Library {
    private final Clock clock;
    private final LibraryPolicy policy;
    private final Map<TitleId, TitleRecord> titles = new HashMap<>();
    private final Map<MemberId, MemberAccount> accounts = new HashMap<>();

    public Library(Clock clock, LibraryPolicy policy, Map<TitleId, Integer> copiesByTitle, Set<MemberId> members) {
        if (clock == null || policy == null) {
            throw new IllegalArgumentException("clock and policy are required");
        }
        this.clock = clock;
        this.policy = policy;
        copiesByTitle.forEach((title, copies) -> titles.put(title, new TitleRecord(title, copies, policy)));
        members.forEach(member -> accounts.put(member, new MemberAccount()));
    }

    /** Lends a copy: the member's reserved copy if they were next in line, else any free copy. */
    public CheckoutResult checkOut(MemberId member, TitleId title) {
        Instant now = clock.instant();
        TitleRecord record = titles.get(title);
        if (record == null) {
            return new CheckoutResult.Rejected(CheckoutResult.Rejection.UNKNOWN_TITLE);
        }
        MemberAccount account = accounts.get(member);
        if (account == null) {
            return new CheckoutResult.Rejected(CheckoutResult.Rejection.UNKNOWN_MEMBER);
        }
        CheckoutResult.Rejection blocked = account.claimSlot(policy.maxLoans());
        if (blocked != null) {
            return new CheckoutResult.Rejected(blocked);
        }
        boolean lent = false;
        try {
            CheckoutResult result = record.checkOut(member, now, today(now));
            lent = result instanceof CheckoutResult.Loaned;
            return result;
        } finally {
            if (!lent) {
                account.releaseSlot();
            }
        }
    }

    /** Ends the loan of one physical copy and assesses any fine to the borrower. */
    public ReturnResult returnCopy(CopyId copy) {
        Instant now = clock.instant();
        TitleRecord record = titles.get(copy.title());
        if (record == null || copy.number() > record.copyCount()) {
            return new ReturnResult.Rejected(ReturnResult.Rejection.UNKNOWN_COPY);
        }
        LocalDate today = today(now);
        Optional<Loan> ended = record.returnCopy(copy, now);
        if (ended.isEmpty()) {
            return new ReturnResult.Rejected(ReturnResult.Rejection.NOT_ON_LOAN);
        }
        long fine = policy.fineFor(ended.get(), today);
        accounts.get(ended.get().member()).completeReturn(fine);
        return new ReturnResult.Returned(ended.get(), today, fine);
    }

    /** Joins the FIFO queue for a title whose copies are all lent or reserved. */
    public HoldResult placeHold(MemberId member, TitleId title) {
        Instant now = clock.instant();
        TitleRecord record = titles.get(title);
        if (record == null) {
            return new HoldResult.Rejected(HoldResult.Rejection.UNKNOWN_TITLE);
        }
        if (!accounts.containsKey(member)) {
            return new HoldResult.Rejected(HoldResult.Rejection.UNKNOWN_MEMBER);
        }
        return record.placeHold(member, now);
    }

    /** Leaves the queue, or gives up a reserved copy. Returns false if the member had no hold. */
    public boolean cancelHold(MemberId member, TitleId title) {
        Instant now = clock.instant();
        TitleRecord record = titles.get(title);
        return record != null && accounts.containsKey(member) && record.cancelHold(member, now);
    }

    /** Pays part or all of the assessed fine and returns what is still owed. */
    public long payFine(MemberId member, long cents) {
        MemberAccount account = accounts.get(member);
        if (account == null) {
            throw new IllegalArgumentException("unknown member " + member);
        }
        return account.pay(cents);
    }

    public Optional<TitleStatus> titleStatus(TitleId title) {
        TitleRecord record = titles.get(title);
        return record == null ? Optional.empty() : Optional.of(record.status(clock.instant()));
    }

    public Optional<MemberStatus> memberStatus(MemberId member) {
        MemberAccount account = accounts.get(member);
        return account == null ? Optional.empty() : Optional.of(account.status());
    }

    /**
     * Cross-aggregate consistency check for tests: per-title invariants plus "account loan counts
     * equal open loans". Only meaningful when no operation is in flight.
     */
    List<String> violations() {
        List<String> problems = new ArrayList<>();
        Map<MemberId, Integer> openByMember = new HashMap<>();
        for (TitleRecord record : titles.values()) {
            problems.addAll(record.violations());
            for (Loan loan : record.openLoans()) {
                openByMember.merge(loan.member(), 1, Integer::sum);
            }
        }
        accounts.forEach((member, account) -> {
            int counted = account.status().activeLoans();
            int open = openByMember.getOrDefault(member, 0);
            if (counted != open) {
                problems.add(member + ": account counts " + counted + " loans but " + open + " are open");
            }
            if (counted > policy.maxLoans()) {
                problems.add(member + ": " + counted + " loans exceed the limit " + policy.maxLoans());
            }
        });
        return problems;
    }

    private LocalDate today(Instant now) {
        return LocalDate.ofInstant(now, policy.zone());
    }
}
