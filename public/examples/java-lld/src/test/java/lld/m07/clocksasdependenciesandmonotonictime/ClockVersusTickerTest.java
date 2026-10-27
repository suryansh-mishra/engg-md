package lld.m07.clocksasdependenciesandmonotonictime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import lld.m07.clocksasdependenciesandmonotonictime.demo.OverflowingDeadline;
import lld.m07.clocksasdependenciesandmonotonictime.demo.WallClockTimeout;
import org.junit.jupiter.api.Test;

class ClockVersusTickerTest {

    private static final Instant NOON = Instant.parse("2025-06-01T12:00:00Z");

    @Test
    void absoluteExpiryReadsTheInjectedWallClockWithNoSleeping() {
        SettableClock clock = new SettableClock(NOON);
        ExpiringToken token = new ExpiringToken(clock, NOON.plusSeconds(60));
        assertFalse(token.isExpired());
        clock.advance(Duration.ofSeconds(59).plusNanos(999_999_999));
        assertFalse(token.isExpired());
        clock.advance(Duration.ofNanos(1));
        assertTrue(token.isExpired(), "boundary is inclusive: now == notAfter is expired");
    }

    @Test
    void anElapsedTimeoutIsUnaffectedByAWallClockStepBackwards() {
        SettableClock wall = new SettableClock(NOON);
        ManualTicker ticker = new ManualTicker(1_000);
        ElapsedTimeout good = new ElapsedTimeout(ticker, Duration.ofSeconds(30));
        WallClockTimeout broken = new WallClockTimeout(wall, Duration.ofSeconds(30));

        ticker.advance(Duration.ofSeconds(40));
        wall.advance(Duration.ofSeconds(40));
        wall.set(NOON.minus(Duration.ofHours(1)));

        assertTrue(good.hasElapsed(), "40 real seconds passed; the ticker saw them");
        assertEquals(Duration.ofSeconds(40), good.elapsed());
        assertFalse(broken.hasElapsed(), "the wall clock stepped back one hour: the timeout will not fire for ~1h");
        assertTrue(broken.measured().isNegative());
    }

    @Test
    void aWallClockStepForwardFiresTheBrokenTimeoutImmediately() {
        SettableClock wall = new SettableClock(NOON);
        WallClockTimeout broken = new WallClockTimeout(wall, Duration.ofSeconds(30));
        ManualTicker ticker = new ManualTicker(0);
        ElapsedTimeout good = new ElapsedTimeout(ticker, Duration.ofSeconds(30));
        wall.set(NOON.plus(Duration.ofDays(1)));
        assertTrue(broken.hasElapsed(), "no real time passed");
        assertFalse(good.hasElapsed());
    }

    @Test
    void differenceBasedComparisonSurvivesCounterWraparoundButAbsoluteComparisonDoesNot() {
        ManualTicker nearTheEnd = new ManualTicker(Long.MAX_VALUE - 10_000_000_000L);
        ElapsedTimeout good = new ElapsedTimeout(nearTheEnd, Duration.ofSeconds(20));
        OverflowingDeadline broken = new OverflowingDeadline(nearTheEnd, Duration.ofSeconds(20));

        assertFalse(good.hasElapsed());
        assertTrue(broken.hasElapsed(), "start + 20s overflowed to a hugely negative deadline: fires at once");

        nearTheEnd.advance(Duration.ofSeconds(19));
        assertFalse(good.hasElapsed());
        nearTheEnd.advance(Duration.ofSeconds(1));
        assertTrue(good.hasElapsed(), "the counter wrapped past Long.MAX_VALUE and the difference is still right");
    }

    @Test
    void systemTickerNeverGoesBackwardsWithinOneJvmRun() {
        Ticker system = Ticker.system();
        long previous = system.nanos();
        for (int i = 0; i < 1_000; i++) {
            long next = system.nanos();
            assertTrue(next - previous >= 0, "differences, not raw values, are the contract");
            previous = next;
        }
    }

    @Test
    void zeroTimeoutIsImmediatelyElapsedAndNegativeIsRejected() {
        ManualTicker ticker = new ManualTicker(5);
        assertTrue(new ElapsedTimeout(ticker, Duration.ZERO).hasElapsed());
        assertThrows(IllegalArgumentException.class, () -> new ElapsedTimeout(ticker, Duration.ofSeconds(-1)));
    }

    @Test
    void clockViewsShareTheSameInstantButNotTheZone() {
        SettableClock clock = new SettableClock(NOON);
        var tokyo = clock.withZone(java.time.ZoneId.of("Asia/Tokyo"));
        clock.advance(Duration.ofMinutes(5));
        assertEquals(clock.instant(), tokyo.instant());
        assertEquals(java.time.ZoneId.of("Asia/Tokyo"), tokyo.getZone());
    }
}
