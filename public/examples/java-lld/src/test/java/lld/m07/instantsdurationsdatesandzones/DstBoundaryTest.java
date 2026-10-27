package lld.m07.instantsdurationsdatesandzones;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import lld.m07.instantsdurationsdatesandzones.BillingCalendar.Resolution;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** DST facts below depend on the JDK's tz database for these 2025 transitions, which are long settled. */
class DstBoundaryTest {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            "Europe/Paris,2025-03-29,PT24H",
            "Europe/Paris,2025-03-30,PT23H",
            "Europe/Paris,2025-10-26,PT25H",
            "America/New_York,2025-03-09,PT23H",
            "America/New_York,2025-11-02,PT25H",
            "America/New_York,2025-11-03,PT24H",
            "Asia/Kolkata,2025-03-30,PT24H"})
    void civilDayLengthDependsOnTheZoneAndTheDate(String zone, String day, String expected) {
        assertEquals(Duration.parse(expected), BillingCalendar.lengthOfDay(LocalDate.parse(day), ZoneId.of(zone)));
    }

    @Test
    void monthBoundariesAddUpToTheRealElapsedTimeNotThirtyOneTimesTwentyFour() {
        List<Instant> march = BillingCalendar.dayBoundaries(YearMonth.of(2025, 3), PARIS);
        List<Instant> october = BillingCalendar.dayBoundaries(YearMonth.of(2025, 10), PARIS);
        assertEquals(32, march.size());
        assertEquals(Duration.ofHours(31 * 24 - 1), Duration.between(march.get(0), march.get(31)));
        assertEquals(Duration.ofHours(31 * 24 + 1), Duration.between(october.get(0), october.get(31)));
    }

    @Test
    void usageSpanningTheSpringGapBillsTwentyThreeHoursOfMinutes() {
        Instant start = BillingCalendar.startOfDay(LocalDate.of(2025, 3, 30), PARIS);
        Instant end = BillingCalendar.startOfDay(LocalDate.of(2025, 3, 31), PARIS);
        assertEquals(23 * 60, BillingCalendar.billableMinutes(start, end));
        assertThrows(IllegalArgumentException.class, () -> BillingCalendar.billableMinutes(end, start));
    }

    @Test
    void gapTimeIsRejectedOrShiftedByTheGapLengthDependingOnPolicy() {
        LocalDateTime parisGap = LocalDateTime.of(2025, 3, 30, 2, 30);
        NonexistentLocalTimeException e = assertThrows(NonexistentLocalTimeException.class,
                () -> BillingCalendar.resolve(parisGap, PARIS, Resolution.REJECT));
        assertEquals(true, e.getMessage().contains("PT1H"));
        assertEquals(Instant.parse("2025-03-30T01:30:00Z"), BillingCalendar.resolve(parisGap, PARIS, Resolution.EARLIER_OFFSET));
        assertEquals(Instant.parse("2025-03-30T01:30:00Z"), BillingCalendar.resolve(parisGap, PARIS, Resolution.LATER_OFFSET));
        LocalDateTime nyGap = LocalDateTime.of(2025, 3, 9, 2, 30);
        assertEquals(Instant.parse("2025-03-09T07:30:00Z"), BillingCalendar.resolve(nyGap, NEW_YORK, Resolution.EARLIER_OFFSET));
    }

    @Test
    void overlapTimeHasTwoInstantsAndTheCallerMustChoose() {
        LocalDateTime parisOverlap = LocalDateTime.of(2025, 10, 26, 2, 30);
        assertThrows(AmbiguousLocalTimeException.class, () -> BillingCalendar.resolve(parisOverlap, PARIS, Resolution.REJECT));
        Instant first = BillingCalendar.resolve(parisOverlap, PARIS, Resolution.EARLIER_OFFSET);
        Instant second = BillingCalendar.resolve(parisOverlap, PARIS, Resolution.LATER_OFFSET);
        assertEquals(Instant.parse("2025-10-26T00:30:00Z"), first);
        assertEquals(Instant.parse("2025-10-26T01:30:00Z"), second);
        assertEquals(Duration.ofHours(1), Duration.between(first, second));
        LocalDateTime nyOverlap = LocalDateTime.of(2025, 11, 2, 1, 30);
        assertEquals(Instant.parse("2025-11-02T05:30:00Z"), BillingCalendar.resolve(nyOverlap, NEW_YORK, Resolution.EARLIER_OFFSET));
        assertEquals(Instant.parse("2025-11-02T06:30:00Z"), BillingCalendar.resolve(nyOverlap, NEW_YORK, Resolution.LATER_OFFSET));
    }

    @Test
    void ordinaryLocalTimesResolveIdenticallyUnderEveryPolicy() {
        LocalDateTime normal = LocalDateTime.of(2025, 6, 1, 12, 0);
        Instant expected = Instant.parse("2025-06-01T10:00:00Z");
        for (Resolution policy : Resolution.values()) {
            assertEquals(expected, BillingCalendar.resolve(normal, PARIS, policy));
        }
    }

    @Test
    void localTimeAloneCannotTellTheTwoOverlapInstantsApartButInstantsCan() {
        ZonedDateTime a = Instant.parse("2025-10-26T00:30:00Z").atZone(PARIS);
        ZonedDateTime b = Instant.parse("2025-10-26T01:30:00Z").atZone(PARIS);
        assertEquals(a.toLocalDateTime(), b.toLocalDateTime(), "both read 02:30 on the wall");
        assertNotEquals(a.toInstant(), b.toInstant());
        assertEquals(ZoneOffset.ofHours(2), a.getOffset());
        assertEquals(ZoneOffset.ofHours(1), b.getOffset());
    }

    @Test
    void plusDaysAndPlusHoursDisagreeAcrossAGap() {
        ZonedDateTime before = ZonedDateTime.of(LocalDateTime.of(2025, 3, 8, 18, 0), NEW_YORK);
        ZonedDateTime calendarDay = BillingCalendar.sameWallTimeNextDay(before);
        ZonedDateTime elapsedDay = BillingCalendar.twentyFourHoursLater(before);
        assertEquals(LocalDateTime.of(2025, 3, 9, 18, 0), calendarDay.toLocalDateTime());
        assertEquals(LocalDateTime.of(2025, 3, 9, 19, 0), elapsedDay.toLocalDateTime());
        assertEquals(Duration.ofHours(23), Duration.between(before, calendarDay));
        assertEquals(calendarDay, before.plus(Period.ofDays(1)));
        assertEquals(elapsedDay, before.plus(Duration.ofDays(1)), "Duration.ofDays(1) is exactly 24 hours");
    }

    @Test
    void addingOneHourWalksThroughTheParisOverlapThreeTimes() {
        ZonedDateTime t = ZonedDateTime.of(LocalDateTime.of(2025, 10, 26, 1, 30), PARIS);
        ZonedDateTime t1 = t.plusHours(1);
        ZonedDateTime t2 = t1.plusHours(1);
        ZonedDateTime t3 = t2.plusHours(1);
        assertEquals("2025-10-26T01:30+02:00[Europe/Paris]", t.toString());
        assertEquals("2025-10-26T02:30+02:00[Europe/Paris]", t1.toString());
        assertEquals("2025-10-26T02:30+01:00[Europe/Paris]", t2.toString());
        assertEquals("2025-10-26T03:30+01:00[Europe/Paris]", t3.toString());
    }

    @Test
    void strictConstructionRejectsAnOffsetThatWasNeverValidForThatLocalTime() {
        LocalDateTime overlap = LocalDateTime.of(2025, 10, 26, 2, 30);
        assertEquals(Instant.parse("2025-10-26T01:30:00Z"),
                BillingCalendar.strict(overlap, ZoneOffset.ofHours(1), PARIS).toInstant());
        assertThrows(DateTimeException.class, () -> BillingCalendar.strict(overlap, ZoneOffset.ofHours(3), PARIS));
        assertThrows(DateTimeException.class,
                () -> BillingCalendar.strict(LocalDateTime.of(2025, 3, 30, 2, 30), ZoneOffset.ofHours(1), PARIS));
    }
}
