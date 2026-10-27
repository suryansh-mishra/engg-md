package lld.cases.library;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Aggregate root for one title. It owns every copy, every open loan of those copies and the FIFO
 * hold queue, so "a copy is lent to at most one member" and "a queue exists only while no copy is
 * free" are enforced inside one monitor. Callers pass in the instant; this class never reads a clock.
 */
final class TitleRecord {
    sealed interface CopyState permits Available, OnLoan, Reserved {
    }

    record Available() implements CopyState {
    }

    record OnLoan(Loan loan) implements CopyState {
    }

    record Reserved(MemberId member, Instant expiresAt) implements CopyState {
    }

    private static final Available AVAILABLE = new Available();

    private final TitleId title;
    private final LibraryPolicy policy;
    private final CopyState[] copies;
    private final ArrayDeque<MemberId> holds = new ArrayDeque<>();

    TitleRecord(TitleId title, int copyCount, LibraryPolicy policy) {
        if (copyCount <= 0) {
            throw new IllegalArgumentException("a title needs at least one copy: " + copyCount);
        }
        this.title = title;
        this.policy = policy;
        this.copies = new CopyState[copyCount];
        Arrays.fill(copies, AVAILABLE);
    }

    int copyCount() {
        return copies.length;
    }

    synchronized CheckoutResult checkOut(MemberId member, Instant now, LocalDate today) {
        expireReservations(now);
        if (loanOf(member).isPresent()) {
            return new CheckoutResult.Rejected(CheckoutResult.Rejection.ALREADY_BORROWED);
        }
        int index = indexReservedFor(member);
        if (index < 0) {
            index = indexOfAvailable();
        }
        if (index < 0) {
            return new CheckoutResult.Rejected(CheckoutResult.Rejection.NO_COPY_AVAILABLE);
        }
        Loan loan = new Loan(new CopyId(title, index + 1), member, today, today.plusDays(policy.loanDays()));
        copies[index] = new OnLoan(loan);
        return new CheckoutResult.Loaned(loan);
    }

    /** Ends the loan of {@code copy}, or returns empty if it is not on loan. */
    synchronized Optional<Loan> returnCopy(CopyId copy, Instant now) {
        expireReservations(now);
        int index = copy.number() - 1;
        if (!(copies[index] instanceof OnLoan onLoan)) {
            return Optional.empty();
        }
        copies[index] = nextState(now);
        return Optional.of(onLoan.loan());
    }

    synchronized HoldResult placeHold(MemberId member, Instant now) {
        expireReservations(now);
        if (loanOf(member).isPresent()) {
            return new HoldResult.Rejected(HoldResult.Rejection.ALREADY_BORROWED);
        }
        if (holds.contains(member) || indexReservedFor(member) >= 0) {
            return new HoldResult.Rejected(HoldResult.Rejection.ALREADY_QUEUED);
        }
        if (indexOfAvailable() >= 0) {
            return new HoldResult.Rejected(HoldResult.Rejection.COPY_AVAILABLE);
        }
        holds.addLast(member);
        return new HoldResult.Queued(holds.size());
    }

    synchronized boolean cancelHold(MemberId member, Instant now) {
        expireReservations(now);
        if (holds.remove(member)) {
            return true;
        }
        int index = indexReservedFor(member);
        if (index < 0) {
            return false;
        }
        copies[index] = nextState(now);
        return true;
    }

    synchronized TitleStatus status(Instant now) {
        expireReservations(now);
        int available = 0;
        int onLoan = 0;
        int reserved = 0;
        for (CopyState state : copies) {
            switch (state) {
                case Available a -> available++;
                case OnLoan l -> onLoan++;
                case Reserved r -> reserved++;
            }
        }
        return new TitleStatus(available, onLoan, reserved, List.copyOf(holds));
    }

    /** Every open loan of this title. */
    synchronized List<Loan> openLoans() {
        List<Loan> loans = new ArrayList<>();
        for (CopyState state : copies) {
            if (state instanceof OnLoan onLoan) {
                loans.add(onLoan.loan());
            }
        }
        return loans;
    }

    /** Human-readable invariant violations; empty means consistent. */
    synchronized List<String> violations() {
        List<String> problems = new ArrayList<>();
        if (!holds.isEmpty() && indexOfAvailable() >= 0) {
            problems.add(title + ": queue is non-empty while a copy is available");
        }
        Set<MemberId> seen = new HashSet<>();
        for (MemberId waiting : holds) {
            if (!seen.add(waiting)) {
                problems.add(title + ": " + waiting + " is queued twice");
            }
        }
        for (int i = 0; i < copies.length; i++) {
            switch (copies[i]) {
                case OnLoan onLoan -> {
                    if (onLoan.loan().copy().number() != i + 1) {
                        problems.add(title + ": loan stored under the wrong copy slot " + (i + 1));
                    }
                    if (!seen.add(onLoan.loan().member())) {
                        problems.add(title + ": " + onLoan.loan().member() + " holds two claims on one title");
                    }
                }
                case Reserved reserved -> {
                    if (!seen.add(reserved.member())) {
                        problems.add(title + ": " + reserved.member() + " holds two claims on one title");
                    }
                }
                case Available a -> {
                }
            }
        }
        return problems;
    }

    private void expireReservations(Instant now) {
        for (int i = 0; i < copies.length; i++) {
            if (copies[i] instanceof Reserved reserved && !now.isBefore(reserved.expiresAt())) {
                copies[i] = nextState(now);
            }
        }
    }

    /** A copy that just became free goes to the head of the queue, or back on the shelf. */
    private CopyState nextState(Instant now) {
        MemberId next = holds.peekFirst();
        if (next == null) {
            return AVAILABLE;
        }
        Instant expiresAt = now.plus(policy.holdPickup());
        holds.removeFirst();
        return new Reserved(next, expiresAt);
    }

    private Optional<Loan> loanOf(MemberId member) {
        for (CopyState state : copies) {
            if (state instanceof OnLoan onLoan && onLoan.loan().member().equals(member)) {
                return Optional.of(onLoan.loan());
            }
        }
        return Optional.empty();
    }

    private int indexReservedFor(MemberId member) {
        for (int i = 0; i < copies.length; i++) {
            if (copies[i] instanceof Reserved reserved && reserved.member().equals(member)) {
                return i;
            }
        }
        return -1;
    }

    private int indexOfAvailable() {
        for (int i = 0; i < copies.length; i++) {
            if (copies[i] instanceof Available) {
                return i;
            }
        }
        return -1;
    }
}
