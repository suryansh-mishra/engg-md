package lld.cases.library;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lld.cases.library.CheckoutResult.Loaned;
import lld.cases.library.CheckoutResult.Rejected;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LibraryTest {
    static final TitleId DUNE = new TitleId("dune");
    static final TitleId EMMA = new TitleId("emma");
    static final TitleId ULYSSES = new TitleId("ulysses");
    static final MemberId ANA = new MemberId("ana");
    static final MemberId BEN = new MemberId("ben");
    static final MemberId CAL = new MemberId("cal");

    private final MutableClock clock = new MutableClock(Instant.parse("2026-03-02T10:00:00Z"));
    private final LibraryPolicy policy =
            new LibraryPolicy(ZoneId.of("Europe/London"), 14, 2, 25, 500, Duration.ofHours(48));

    private Library library() {
        return new Library(
                clock,
                policy,
                Map.of(DUNE, 2, EMMA, 1, ULYSSES, 1),
                Set.of(ANA, BEN, CAL));
    }

    private Loan loan(CheckoutResult result) {
        return ((Loaned) result).loan();
    }

    private void assertConsistent(Library library) {
        assertEquals(List.of(), library.violations());
    }

    @Test
    void checkoutLendsACopyAndSetsTheDueDateInTheLibraryZone() {
        Library library = library();

        Loan loan = loan(library.checkOut(ANA, DUNE));

        assertEquals(new CopyId(DUNE, 1), loan.copy());
        assertEquals(LocalDate.parse("2026-03-02"), loan.borrowedOn());
        assertEquals(LocalDate.parse("2026-03-16"), loan.dueOn());
        assertEquals(new MemberStatus(1, 0), library.memberStatus(ANA).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void theCalendarDayFollowsTheZoneNotUtc() {
        // 23:30 UTC on 24 Oct is 00:30 BST on 25 Oct in London, the day the clocks go back.
        clock.set(Instant.parse("2026-10-24T23:30:00Z"));
        Library library = library();

        Loan loan = loan(library.checkOut(ANA, EMMA));

        assertEquals(LocalDate.parse("2026-10-25"), loan.borrowedOn());
        assertEquals(LocalDate.parse("2026-11-08"), loan.dueOn());
    }

    @Test
    void twoCopiesOfOneTitleAreLentSeparatelyAndTheThirdRequestIsRejected() {
        Library library = library();

        assertEquals(1, loan(library.checkOut(ANA, DUNE)).copy().number());
        assertEquals(2, loan(library.checkOut(BEN, DUNE)).copy().number());
        assertEquals(
                new Rejected(CheckoutResult.Rejection.NO_COPY_AVAILABLE), library.checkOut(CAL, DUNE));

        assertEquals(new TitleStatus(0, 2, 0, List.of()), library.titleStatus(DUNE).orElseThrow());
        assertEquals(new MemberStatus(0, 0), library.memberStatus(CAL).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void returningOneCopyFreesThatCopyNotTheTitle() {
        Library library = library();
        library.checkOut(ANA, DUNE);
        library.checkOut(BEN, DUNE);

        library.returnCopy(new CopyId(DUNE, 2));

        assertEquals(new TitleStatus(1, 1, 0, List.of()), library.titleStatus(DUNE).orElseThrow());
        assertEquals(new MemberStatus(1, 0), library.memberStatus(ANA).orElseThrow());
        assertEquals(new MemberStatus(0, 0), library.memberStatus(BEN).orElseThrow());
        assertEquals(
                new ReturnResult.Rejected(ReturnResult.Rejection.NOT_ON_LOAN),
                library.returnCopy(new CopyId(DUNE, 2)));
        assertConsistent(library);
    }

    @Test
    void aMemberCannotBorrowTheSameTitleTwiceAndTheFailedAttemptKeepsNoSlot() {
        Library library = library();
        library.checkOut(ANA, DUNE);

        assertEquals(new Rejected(CheckoutResult.Rejection.ALREADY_BORROWED), library.checkOut(ANA, DUNE));

        assertEquals(new MemberStatus(1, 0), library.memberStatus(ANA).orElseThrow());
        assertTrue(library.checkOut(ANA, EMMA) instanceof Loaned);
        assertConsistent(library);
    }

    @Test
    void theMemberLimitRejectsWithoutChangingAnything() {
        Library library = library();
        library.checkOut(ANA, DUNE);
        library.checkOut(ANA, EMMA);

        assertEquals(new Rejected(CheckoutResult.Rejection.LIMIT_REACHED), library.checkOut(ANA, ULYSSES));

        assertEquals(new TitleStatus(1, 0, 0, List.of()), library.titleStatus(ULYSSES).orElseThrow());
        assertEquals(new MemberStatus(2, 0), library.memberStatus(ANA).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void unknownTitleAndMemberAreRejectedBeforeAnyStateChanges() {
        Library library = library();

        assertEquals(
                new Rejected(CheckoutResult.Rejection.UNKNOWN_TITLE),
                library.checkOut(ANA, new TitleId("missing")));
        assertEquals(
                new Rejected(CheckoutResult.Rejection.UNKNOWN_MEMBER),
                library.checkOut(new MemberId("zed"), DUNE));
        assertEquals(
                new ReturnResult.Rejected(ReturnResult.Rejection.UNKNOWN_COPY),
                library.returnCopy(new CopyId(DUNE, 3)));
        assertTrue(library.titleStatus(new TitleId("missing")).isEmpty());
        assertTrue(library.memberStatus(new MemberId("zed")).isEmpty());
        assertConsistent(library);
    }

    @ParameterizedTest(name = "returned {0} days after the due date owes {1} cents")
    @CsvSource({"-3,0", "0,0", "1,25", "2,50", "19,475", "20,500", "21,500", "4000,500"})
    void fineIsPerFullDayAfterTheDueDateAndCapped(long daysAfterDue, long expectedCents) {
        Library library = library();
        loan(library.checkOut(ANA, EMMA));
        clock.set(Instant.parse("2026-03-16T12:00:00Z").plus(Duration.ofDays(daysAfterDue)));

        ReturnResult result = library.returnCopy(new CopyId(EMMA, 1));

        assertEquals(expectedCents, ((ReturnResult.Returned) result).fineCents());
        assertEquals(expectedCents, library.memberStatus(ANA).orElseThrow().outstandingFineCents());
        assertConsistent(library);
    }

    @Test
    void lateByCalendarDayAcrossTheEndOfDaylightSavingTime() {
        // Due 25 Oct (London). 23:30 UTC on 25 Oct is still 23:30 GMT on the due date; 00:10 UTC on 26 Oct is one day late.
        clock.set(Instant.parse("2026-10-11T12:00:00Z"));
        Library library = library();
        loan(library.checkOut(ANA, EMMA));

        clock.set(Instant.parse("2026-10-25T23:30:00Z"));
        ReturnResult onDueDate = library.returnCopy(new CopyId(EMMA, 1));
        assertEquals(0, ((ReturnResult.Returned) onDueDate).fineCents());

        loan(library.checkOut(BEN, EMMA));
        clock.set(Instant.parse("2026-11-09T00:10:00Z"));
        ReturnResult late = library.returnCopy(new CopyId(EMMA, 1));
        assertEquals(25, ((ReturnResult.Returned) late).fineCents());
    }

    @Test
    void anAssessedFineBlocksCheckoutUntilItIsPaidInFull() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        clock.advance(Duration.ofDays(16));
        library.returnCopy(new CopyId(EMMA, 1));
        assertEquals(50, library.memberStatus(ANA).orElseThrow().outstandingFineCents());

        assertEquals(new Rejected(CheckoutResult.Rejection.FINES_OUTSTANDING), library.checkOut(ANA, DUNE));
        assertEquals(20, library.payFine(ANA, 30));
        assertEquals(new Rejected(CheckoutResult.Rejection.FINES_OUTSTANDING), library.checkOut(ANA, DUNE));
        assertEquals(0, library.payFine(ANA, 20));

        assertTrue(library.checkOut(ANA, DUNE) instanceof Loaned);
        assertEquals(new MemberStatus(1, 0), library.memberStatus(ANA).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void paymentsMustBePositiveAndNeverExceedTheFine() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        clock.advance(Duration.ofDays(15));
        library.returnCopy(new CopyId(EMMA, 1));

        assertThrows(IllegalArgumentException.class, () -> library.payFine(ANA, 0));
        assertThrows(IllegalArgumentException.class, () -> library.payFine(ANA, 26));
        assertThrows(IllegalArgumentException.class, () -> library.payFine(new MemberId("zed"), 1));
        assertEquals(25, library.memberStatus(ANA).orElseThrow().outstandingFineCents());
    }

    @Test
    void holdsAreServedInArrivalOrderAndTheFreedCopyIsReserved() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        assertEquals(new HoldResult.Queued(1), library.placeHold(BEN, EMMA));
        assertEquals(new HoldResult.Queued(2), library.placeHold(CAL, EMMA));

        library.returnCopy(new CopyId(EMMA, 1));

        assertEquals(new TitleStatus(0, 0, 1, List.of(CAL)), library.titleStatus(EMMA).orElseThrow());
        assertEquals(new Rejected(CheckoutResult.Rejection.NO_COPY_AVAILABLE), library.checkOut(CAL, EMMA));
        assertEquals(new MemberStatus(0, 0), library.memberStatus(CAL).orElseThrow());
        assertEquals(new CopyId(EMMA, 1), loan(library.checkOut(BEN, EMMA)).copy());
        assertEquals(new TitleStatus(0, 1, 0, List.of(CAL)), library.titleStatus(EMMA).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void anUnclaimedReservationPassesToTheNextHolderAfterThePickupWindow() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        library.placeHold(BEN, EMMA);
        library.placeHold(CAL, EMMA);
        library.returnCopy(new CopyId(EMMA, 1));

        clock.advance(Duration.ofHours(47));
        assertEquals(new Rejected(CheckoutResult.Rejection.NO_COPY_AVAILABLE), library.checkOut(CAL, EMMA));
        clock.advance(Duration.ofHours(1));

        assertEquals(new TitleStatus(0, 0, 1, List.of()), library.titleStatus(EMMA).orElseThrow());
        assertTrue(library.checkOut(CAL, EMMA) instanceof Loaned);
        assertEquals(new Rejected(CheckoutResult.Rejection.NO_COPY_AVAILABLE), library.checkOut(BEN, EMMA));
        assertConsistent(library);
    }

    @Test
    void anExpiredReservationWithNoQueueReturnsTheCopyToTheShelf() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        library.placeHold(BEN, EMMA);
        library.returnCopy(new CopyId(EMMA, 1));

        clock.advance(Duration.ofHours(48));

        assertEquals(new TitleStatus(1, 0, 0, List.of()), library.titleStatus(EMMA).orElseThrow());
        assertTrue(library.checkOut(CAL, EMMA) instanceof Loaned);
    }

    @Test
    void aHolderAtTheLoanLimitCannotUseTheReservationButKeepsItUntilItExpires() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        library.placeHold(BEN, EMMA);
        library.checkOut(BEN, DUNE);
        library.checkOut(BEN, ULYSSES);
        library.returnCopy(new CopyId(EMMA, 1));

        assertEquals(new Rejected(CheckoutResult.Rejection.LIMIT_REACHED), library.checkOut(BEN, EMMA));
        assertEquals(new TitleStatus(0, 0, 1, List.of()), library.titleStatus(EMMA).orElseThrow());

        library.returnCopy(new CopyId(ULYSSES, 1));
        assertTrue(library.checkOut(BEN, EMMA) instanceof Loaned);
        assertConsistent(library);
    }

    @Test
    void cancellingFromTheQueueAndCancellingAReservationBothKeepTheQueueConsistent() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        library.placeHold(BEN, EMMA);
        library.placeHold(CAL, EMMA);

        assertTrue(library.cancelHold(CAL, EMMA));
        assertFalse(library.cancelHold(CAL, EMMA));
        library.returnCopy(new CopyId(EMMA, 1));
        assertTrue(library.cancelHold(BEN, EMMA));

        assertEquals(new TitleStatus(1, 0, 0, List.of()), library.titleStatus(EMMA).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void holdRequestsAreRejectedWhenTheyMakeNoSense() {
        Library library = library();

        assertEquals(
                new HoldResult.Rejected(HoldResult.Rejection.COPY_AVAILABLE), library.placeHold(BEN, EMMA));
        library.checkOut(ANA, EMMA);
        assertEquals(
                new HoldResult.Rejected(HoldResult.Rejection.ALREADY_BORROWED), library.placeHold(ANA, EMMA));
        library.placeHold(BEN, EMMA);
        assertEquals(
                new HoldResult.Rejected(HoldResult.Rejection.ALREADY_QUEUED), library.placeHold(BEN, EMMA));
        assertEquals(
                new HoldResult.Rejected(HoldResult.Rejection.UNKNOWN_TITLE),
                library.placeHold(BEN, new TitleId("missing")));
        assertEquals(
                new HoldResult.Rejected(HoldResult.Rejection.UNKNOWN_MEMBER),
                library.placeHold(new MemberId("zed"), EMMA));
        assertConsistent(library);
    }

    @Test
    void constructionRejectsBadInput() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new Library(clock, policy, Map.of(DUNE, 0), Set.of(ANA)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new LibraryPolicy(ZoneId.of("UTC"), 14, 2, 25, 10, Duration.ofHours(1)));
        assertThrows(IllegalArgumentException.class, () -> new CopyId(DUNE, 0));
    }

    @Test
    void fineCeilingDoesNotOverflowWhenTheCapIsLongMaxValue() {
        LibraryPolicy extreme = new LibraryPolicy(ZoneId.of("UTC"), 1, 1, 2, Long.MAX_VALUE, Duration.ofHours(1));
        Loan loan = new Loan(new CopyId(EMMA, 1), ANA, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 2));

        assertEquals(2, extreme.fineFor(loan, LocalDate.of(2026, 3, 3)));
    }

    @Test
    void policyRejectsFineCapsThatCannotFitForAllOutstandingLoans() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new LibraryPolicy(ZoneId.of("UTC"), 1, 2, 1, Long.MAX_VALUE, Duration.ofHours(1)));
    }

    @Test
    void theLargestSupportedFineCapCanBeAssessedForEveryActiveLoan() {
        long cap = Long.MAX_VALUE / 2;
        LibraryPolicy extreme = new LibraryPolicy(ZoneId.of("UTC"), 1, 2, cap, cap, Duration.ofHours(1));
        Library library = new Library(clock, extreme, Map.of(DUNE, 1, EMMA, 1), Set.of(ANA));
        library.checkOut(ANA, DUNE);
        library.checkOut(ANA, EMMA);
        clock.advance(Duration.ofDays(2));

        library.returnCopy(new CopyId(DUNE, 1));
        library.returnCopy(new CopyId(EMMA, 1));

        assertEquals(new MemberStatus(0, Long.MAX_VALUE - 1), library.memberStatus(ANA).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void aClockOutsideTheCalendarRangeCannotEndALoanWithoutUpdatingItsAccount() {
        Library library = library();
        library.checkOut(ANA, EMMA);
        clock.set(Instant.MAX);

        assertThrows(DateTimeException.class, () -> library.returnCopy(new CopyId(EMMA, 1)));

        clock.set(Instant.parse("2026-03-02T10:00:00Z"));
        assertEquals(1, library.titleStatus(EMMA).orElseThrow().onLoan());
        assertConsistent(library);
    }

    @Test
    void anUnrepresentablePickupDeadlineDoesNotRemoveTheNextHold() {
        LibraryPolicy extreme =
                new LibraryPolicy(ZoneId.of("UTC"), 1, 2, 25, 500, Duration.ofDays(400_000_000_000L));
        Library library = new Library(clock, extreme, Map.of(EMMA, 1), Set.of(ANA, BEN));
        library.checkOut(ANA, EMMA);
        library.placeHold(BEN, EMMA);

        assertThrows(DateTimeException.class, () -> library.returnCopy(new CopyId(EMMA, 1)));

        assertEquals(new TitleStatus(0, 1, 0, List.of(BEN)), library.titleStatus(EMMA).orElseThrow());
        assertConsistent(library);
    }

    @Test
    void anOverflowingAccountUpdateDoesNotReleaseItsLoanSlot() {
        MemberAccount account = new MemberAccount();
        account.claimSlot(2);
        account.claimSlot(2);
        account.completeReturn(Long.MAX_VALUE);

        assertThrows(ArithmeticException.class, () -> account.completeReturn(1));

        assertEquals(new MemberStatus(1, Long.MAX_VALUE), account.status());
    }
}
