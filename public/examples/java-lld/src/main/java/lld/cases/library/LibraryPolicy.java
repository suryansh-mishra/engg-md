package lld.cases.library;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * Tunable rules. Fines are whole cents: one {@code finePerDayCents} per full calendar day after the
 * due date, never more than {@code fineCapCents}.
 */
public record LibraryPolicy(
        ZoneId zone,
        int loanDays,
        int maxLoans,
        long finePerDayCents,
        long fineCapCents,
        Duration holdPickup) {

    public LibraryPolicy {
        if (zone == null || holdPickup == null) {
            throw new IllegalArgumentException("zone and holdPickup are required");
        }
        if (loanDays <= 0 || maxLoans <= 0) {
            throw new IllegalArgumentException("loanDays and maxLoans must be positive");
        }
        if (finePerDayCents <= 0 || fineCapCents < finePerDayCents) {
            throw new IllegalArgumentException("fine rate must be positive and the cap at least one day's fine");
        }
        if (fineCapCents > Long.MAX_VALUE / maxLoans) {
            throw new IllegalArgumentException("fines for all active loans must fit in a long");
        }
        if (holdPickup.isZero() || holdPickup.isNegative()) {
            throw new IllegalArgumentException("holdPickup must be positive");
        }
    }

    /** Fine owed if {@code loan} were returned on {@code returnedOn}. A return on the due date is free. */
    public long fineFor(Loan loan, LocalDate returnedOn) {
        long daysLate = ChronoUnit.DAYS.between(loan.dueOn(), returnedOn);
        if (daysLate <= 0) {
            return 0;
        }
        long daysToReachCap = 1 + (fineCapCents - 1) / finePerDayCents;
        return daysLate >= daysToReachCap ? fineCapCents : daysLate * finePerDayCents;
    }
}
