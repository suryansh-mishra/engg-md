package lld.m07.instantsdurationsdatesandzones;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Billing-boundary arithmetic. Rules of this class: storage and comparison use {@link Instant}; a zone is
 * applied only at the edges (turning a customer-visible local date or wall time into an instant). All methods
 * are pure and thread-safe.
 */
public final class BillingCalendar {

    /** What to do with a local date-time that a zone's rules make non-unique. */
    public enum Resolution {
        /** Throw on both a gap and an overlap. */
        REJECT,
        /** Gap: shift forward by the gap length. Overlap: first occurrence (summer/earlier offset). */
        EARLIER_OFFSET,
        /** Gap: shift forward by the gap length. Overlap: second occurrence (winter/later offset). */
        LATER_OFFSET
    }

    private BillingCalendar() {
    }

    /** Start of the civil day as an instant. Not always midnight: some zones skip midnight on DST days. */
    public static Instant startOfDay(LocalDate day, ZoneId zone) {
        Objects.requireNonNull(day, "day");
        Objects.requireNonNull(zone, "zone");
        return day.atStartOfDay(zone).toInstant();
    }

    /** Real elapsed length of the civil day: 23h, 24h or 25h around a one-hour DST change. */
    public static Duration lengthOfDay(LocalDate day, ZoneId zone) {
        return Duration.between(startOfDay(day, zone), startOfDay(day.plusDays(1), zone));
    }

    /** Boundaries of every civil day of the month, including the end-exclusive start of next month. */
    public static List<Instant> dayBoundaries(YearMonth month, ZoneId zone) {
        List<Instant> boundaries = new ArrayList<>();
        for (LocalDate d = month.atDay(1); !d.isAfter(month.atEndOfMonth().plusDays(1)); d = d.plusDays(1)) {
            boundaries.add(startOfDay(d, zone));
        }
        return boundaries;
    }

    /** Whole minutes of usage in [start, end), measured on the instant timeline, independent of zones. */
    public static long billableMinutes(Instant start, Instant end) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("end " + end + " is before start " + start);
        }
        return Duration.between(start, end).toMinutes();
    }

    /** The same wall-clock time on the next civil day (calendar arithmetic, "a conceptual day"). */
    public static ZonedDateTime sameWallTimeNextDay(ZonedDateTime from) {
        return from.plusDays(1);
    }

    /** Exactly 24 elapsed hours later (instant arithmetic). Wall-clock time may differ across a DST change. */
    public static ZonedDateTime twentyFourHoursLater(ZonedDateTime from) {
        return from.plusHours(24);
    }

    /** Turns user-entered wall time into an instant, making the gap/overlap policy explicit. */
    public static Instant resolve(LocalDateTime local, ZoneId zone, Resolution policy) {
        Objects.requireNonNull(local, "local");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(policy, "policy");
        ZoneRules rules = zone.getRules();
        List<ZoneOffset> offsets = rules.getValidOffsets(local);
        if (offsets.size() == 1) {
            return local.toInstant(offsets.get(0));
        }
        ZoneOffsetTransition transition = rules.getTransition(local);
        if (offsets.isEmpty()) {
            if (policy == Resolution.REJECT) {
                throw new NonexistentLocalTimeException(local + " does not exist in " + zone
                        + " (gap of " + transition.getDuration() + ")");
            }
            return local.plus(transition.getDuration()).toInstant(transition.getOffsetAfter());
        }
        return switch (policy) {
            case REJECT -> throw new AmbiguousLocalTimeException(local + " occurs twice in " + zone);
            case EARLIER_OFFSET -> local.toInstant(transition.getOffsetBefore());
            case LATER_OFFSET -> local.toInstant(transition.getOffsetAfter());
        };
    }

    /** Strict construction of a stored (local, offset, zone) triple: throws a {@code DateTimeException} if the offset is invalid for that local time. */
    public static ZonedDateTime strict(LocalDateTime local, ZoneOffset offset, ZoneId zone) {
        return ZonedDateTime.ofStrict(local, offset, zone);
    }
}
