package lld.cases.library;

/**
 * Aggregate root for one member: the loan count and assessed fines. It never touches a title and is
 * never locked together with one.
 */
final class MemberAccount {
    private int activeLoans;
    private long outstandingFineCents;

    /** Claims one loan slot, or says why not. A claimed slot must be released or completed. */
    synchronized CheckoutResult.Rejection claimSlot(int maxLoans) {
        if (outstandingFineCents > 0) {
            return CheckoutResult.Rejection.FINES_OUTSTANDING;
        }
        if (activeLoans >= maxLoans) {
            return CheckoutResult.Rejection.LIMIT_REACHED;
        }
        activeLoans++;
        return null;
    }

    synchronized void releaseSlot() {
        if (activeLoans == 0) {
            throw new IllegalStateException("no slot to release");
        }
        activeLoans--;
    }

    synchronized void completeReturn(long fineCents) {
        long updatedFineCents = Math.addExact(outstandingFineCents, fineCents);
        releaseSlot();
        outstandingFineCents = updatedFineCents;
    }

    synchronized long pay(long cents) {
        if (cents <= 0 || cents > outstandingFineCents) {
            throw new IllegalArgumentException("payment " + cents + " does not fit fine " + outstandingFineCents);
        }
        outstandingFineCents -= cents;
        return outstandingFineCents;
    }

    synchronized MemberStatus status() {
        return new MemberStatus(activeLoans, outstandingFineCents);
    }
}
