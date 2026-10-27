package lld.m10.propertybasedtestsforinvariants.demo;

import java.util.ArrayList;
import java.util.List;

/**
 * Broken on purpose: truncates each share and drops the remainder, so money disappears whenever
 * the ratios do not divide the total evenly. Example-based tests with "nice" numbers
 * (100 split 1:1) pass; a property over random inputs does not.
 */
public final class DroppingAllocator {
    private DroppingAllocator() {}

    public static List<Long> allocate(long total, List<Integer> ratios) {
        long sum = 0;
        for (int ratio : ratios) {
            sum += ratio;
        }
        List<Long> shares = new ArrayList<>();
        for (int ratio : ratios) {
            shares.add(total * ratio / sum);
        }
        return shares;
    }
}
