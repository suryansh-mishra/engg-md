package lld.m08.thejavamemorymodelinpractice;

import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.join;
import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.lock;
import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.read;
import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.start;
import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.unlock;
import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.volatileRead;
import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.volatileWrite;
import static lld.m08.thejavamemorymodelinpractice.HappensBefore.Action.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.m08.thejavamemorymodelinpractice.HappensBefore.Race;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class MemoryModelWorksheetTest {

    @Test
    void worksheet1_unsynchronizedWriteAndReadAreADataRace() {
        HappensBefore hb = new HappensBefore(List.of(write("T1", "x"), read("T2", "x")));
        assertEquals(List.of(new Race(0, 1)), hb.dataRaces());
    }

    @Test
    void worksheet2_volatileFlagOrdersThePlainWriteBeforeThePlainRead() {
        HappensBefore hb = new HappensBefore(List.of(
                write("T1", "data"), volatileWrite("T1", "ready"), volatileRead("T2", "ready"), read("T2", "data")));
        assertTrue(hb.dataRaces().isEmpty());
        assertTrue(hb.happensBefore(0, 3));
    }

    @Test
    void worksheet3_readingTheFlagBeforeTheWriteCreatesNoEdge() {
        HappensBefore hb = new HappensBefore(List.of(
                volatileRead("T2", "ready"), write("T1", "data"), volatileWrite("T1", "ready"), read("T2", "data")));
        assertEquals(List.of(new Race(1, 3)), hb.dataRaces());
        assertFalse(hb.happensBefore(2, 0));
    }

    @Test
    void worksheet4_sameMonitorOrdersTheAccessesButDifferentMonitorsDoNot() {
        HappensBefore same = new HappensBefore(List.of(
                lock("T1", "m"), write("T1", "x"), unlock("T1", "m"), lock("T2", "m"), read("T2", "x"), unlock("T2", "m")));
        assertTrue(same.dataRaces().isEmpty());
        HappensBefore different = new HappensBefore(List.of(
                lock("T1", "m1"), write("T1", "x"), unlock("T1", "m1"),
                lock("T2", "m2"), read("T2", "x"), unlock("T2", "m2")));
        assertEquals(List.of(new Race(1, 4)), different.dataRaces());
    }

    @Test
    void worksheet5_startAndJoinOrderTheParentAndChild() {
        HappensBefore hb = new HappensBefore(List.of(
                write("main", "x"), start("main", "t"), read("t", "x"), write("t", "y"), join("main", "t"), read("main", "y")));
        assertTrue(hb.dataRaces().isEmpty());
        assertTrue(hb.happensBefore(0, 2));
        assertTrue(hb.happensBefore(3, 5));
    }

    @Test
    void worksheet6_correctlySynchronizedAccessesCanStillLoseAnUpdate() {
        HappensBefore hb = new HappensBefore(List.of(
                volatileRead("T1", "c"), volatileRead("T2", "c"), volatileWrite("T1", "c"), volatileWrite("T2", "c")));
        assertTrue(hb.dataRaces().isEmpty());
    }

    @Test
    void joinWithoutTheStartEdgeLeavesTheChildWriteRacing() {
        HappensBefore hb = new HappensBefore(List.of(write("main", "x"), read("t", "x")));
        assertEquals(1, hb.dataRaces().size());
    }

    @Test
    @Timeout(20)
    void realThreadsStartAndJoinGiveTheSameOrdersAsWorksheet5() throws Exception {
        int[] shared = new int[2];
        shared[0] = 11;
        Thread child = new Thread(() -> {
            shared[1] = shared[0] + 1;
        }, "child");
        child.start();
        child.join(5_000);
        assertFalse(child.isAlive());
        assertEquals(12, shared[1]);
    }

    @Test
    @Timeout(20)
    void volatileLongIsNeverTornBetweenTwoBitPatterns() throws Exception {
        // JLS 17.7: volatile long reads and writes are atomic. Bounded: 300k writes and reads.
        class Cell {
            volatile long value;
        }
        Cell cell = new Cell();
        int rounds = 300_000;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> writer = pool.submit(() -> {
                for (int i = 0; i < rounds; i++) {
                    cell.value = (i & 1) == 0 ? 0L : -1L;
                }
            });
            int torn = 0;
            for (int i = 0; i < rounds; i++) {
                long seen = cell.value;
                if (seen != 0L && seen != -1L) {
                    torn++;
                }
            }
            writer.get(10, TimeUnit.SECONDS);
            assertEquals(0, torn);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
