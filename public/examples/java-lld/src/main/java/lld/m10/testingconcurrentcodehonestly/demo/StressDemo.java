package lld.m10.testingconcurrentcodehonestly.demo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import lld.m10.testingconcurrentcodehonestly.ConcurrentHarness;
import lld.m10.testingconcurrentcodehonestly.SeatMap;

/**
 * Manual, NOT part of the test suite: books the same seats from several threads against the
 * broken map with a no-op hook and reports how often a double booking was observed. The count is
 * machine-, JVM- and load-dependent; a result of zero would not show the code is correct. Run with
 * {@code java -cp <build-dir>/classes lld.m10.testingconcurrentcodehonestly.demo.StressDemo}.
 */
public final class StressDemo {
    private StressDemo() {}

    public static void main(String[] args) {
        int rounds = 2_000;
        int threads = 4;
        int seatsPerRound = 50;
        int doubleBooked = 0;
        for (int round = 0; round < rounds; round++) {
            SeatMap map = new CheckThenActSeatMap(() -> {});
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                String customer = "c" + t;
                tasks.add(() -> {
                    int won = 0;
                    for (int seat = 0; seat < seatsPerRound; seat++) {
                        if (map.book(seat, customer)) {
                            won++;
                        }
                    }
                    return won;
                });
            }
            int totalWins = ConcurrentHarness.runAll(tasks, Duration.ofSeconds(10)).stream().mapToInt(Integer::intValue).sum();
            if (totalWins != seatsPerRound) {
                doubleBooked++;
            }
        }
        System.out.println("rounds=" + rounds + " threads=" + threads + " rounds-with-a-double-booking=" + doubleBooked
                + " java=" + Runtime.version().feature());
    }
}
