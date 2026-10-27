package lld.m10.propertybasedtestsforinvariants;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a non-negative amount of minor units across parts in proportion to positive integer
 * ratios, using the largest-remainder method.
 *
 * <p>Invariants (these are the properties the tests check): the shares sum exactly to the total;
 * every share is {@code floor} or {@code ceil} of the exact proportional share; no share is
 * negative. Each share starts at {@code floor(total * ratio / ratioSum)}; the leftover units, fewer
 * than the number of parts, go one each to the parts with the largest fractional remainders
 * (ties: lower index first).
 *
 * <p>Thread safety: stateless.
 */
public final class Allocator {
    private Allocator() {}

    public static List<Long> allocate(long total, List<Integer> ratios) {
        if (total < 0) {
            throw new IllegalArgumentException("total must not be negative");
        }
        if (ratios.isEmpty()) {
            throw new IllegalArgumentException("need at least one ratio");
        }
        long sum = 0;
        for (int ratio : ratios) {
            if (ratio <= 0) {
                throw new IllegalArgumentException("ratios must be positive");
            }
            sum += ratio;
        }
        int n = ratios.size();
        long[] shares = new long[n];
        long[] remainders = new long[n];
        long allocated = 0;
        for (int i = 0; i < n; i++) {
            long product = Math.multiplyExact(total, (long) ratios.get(i));
            shares[i] = product / sum;
            remainders[i] = product % sum;
            allocated += shares[i];
        }
        long leftover = total - allocated;
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            order.add(i);
        }
        order.sort((a, b) -> remainders[a] != remainders[b] ? Long.compare(remainders[b], remainders[a]) : Integer.compare(a, b));
        for (int k = 0; k < leftover; k++) {
            shares[order.get(k)]++;
        }
        List<Long> result = new ArrayList<>(n);
        for (long share : shares) {
            result.add(share);
        }
        return result;
    }
}
