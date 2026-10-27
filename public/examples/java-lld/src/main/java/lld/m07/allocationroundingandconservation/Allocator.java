package lld.m07.allocationroundingandconservation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import lld.m07.moneyminorunitsandbigdecimal.Money;

/**
 * Splits a {@link Money} amount across weights so that the shares add up to the total EXACTLY.
 *
 * <p>Rule (largest remainder, documented and deterministic): each share starts at
 * {@code floor(|total| * weight / sumOfWeights)} in minor units; the leftover minor units
 * (always fewer than the number of non-zero weights) go one each to the entries with the largest fractional
 * remainder, ties broken by the lowest index. A negative total is allocated as its absolute value and negated,
 * so {@code allocate(-x)} is exactly the mirror image of {@code allocate(x)}. Intermediate math uses
 * {@link BigInteger}, so large totals and weights cannot overflow; only the final shares must fit a long,
 * and they always do because each share's magnitude is at most the total's.
 *
 * <p>Stateless and thread-safe.
 */
public final class Allocator {

    private Allocator() {
    }

    public static List<Money> allocate(Money total, long... weights) {
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(weights, "weights");
        if (weights.length == 0) {
            throw new IllegalArgumentException("at least one weight is required");
        }
        BigInteger sum = BigInteger.ZERO;
        for (int i = 0; i < weights.length; i++) {
            if (weights[i] < 0) {
                throw new IllegalArgumentException("weight " + i + " is negative: " + weights[i]);
            }
            sum = sum.add(BigInteger.valueOf(weights[i]));
        }
        if (sum.signum() == 0) {
            throw new IllegalArgumentException("weights must not all be zero");
        }

        BigInteger magnitude = BigInteger.valueOf(total.minorUnits()).abs();
        BigInteger[] floors = new BigInteger[weights.length];
        BigInteger[] remainders = new BigInteger[weights.length];
        BigInteger distributed = BigInteger.ZERO;
        for (int i = 0; i < weights.length; i++) {
            BigInteger[] qr = magnitude.multiply(BigInteger.valueOf(weights[i])).divideAndRemainder(sum);
            floors[i] = qr[0];
            remainders[i] = qr[1];
            distributed = distributed.add(qr[0]);
        }
        int leftover = magnitude.subtract(distributed).intValueExact();

        List<Integer> byRemainder = new ArrayList<>();
        for (int i = 0; i < weights.length; i++) {
            byRemainder.add(i);
        }
        byRemainder.sort(Comparator.<Integer, BigInteger>comparing(i -> remainders[i]).reversed()
                .thenComparingInt(i -> i));
        for (int k = 0; k < leftover; k++) {
            int winner = byRemainder.get(k);
            floors[winner] = floors[winner].add(BigInteger.ONE);
        }

        boolean negative = total.signum() < 0;
        List<Money> shares = new ArrayList<>(weights.length);
        for (BigInteger share : floors) {
            long minor = negative ? share.negate().longValueExact() : share.longValueExact();
            shares.add(new Money(total.currency(), minor));
        }
        return List.copyOf(shares);
    }

    /** Convenience: {@code parts} equal shares, the remainder going to the lowest indexes. */
    public static List<Money> allocateEqually(Money total, int parts) {
        if (parts <= 0) {
            throw new IllegalArgumentException("parts must be > 0 but was " + parts);
        }
        long[] weights = new long[parts];
        java.util.Arrays.fill(weights, 1L);
        return allocate(total, weights);
    }
}
