package lld.m10.propertybasedtestsforinvariants;

import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/**
 * A deliberately small, dependency-free property runner: seeded generation, greedy shrinking,
 * and a failure report that carries the seed needed to replay the exact case.
 *
 * <p>Case {@code i} of a run is generated from its own seed ({@link #caseSeed(long, int)}), not
 * from the stream state left by earlier cases, so a failure can be replayed alone with
 * {@link #generateCase(long, Generator)}. The runner is not a substitute for a mature library
 * (it has no size scaling and only greedy shrinking); it exists to make the mechanism visible.
 * A property that passes for N cases has not been proved: the result type has no "proved" state.
 *
 * <p>Thread safety: stateless; run on one thread.
 */
public final class Properties {
    private Properties() {}

    @FunctionalInterface
    public interface Generator<T> {
        T generate(RandomGenerator random);
    }

    @FunctionalInterface
    public interface Shrinker<T> {
        /** Strictly "smaller" candidates of the value, most aggressive first. */
        List<T> candidates(T value);
    }

    public record Failure<T>(int caseIndex, long caseSeed, T original, T shrunk, int shrinkSteps, String reason) {}

    /** {@code failure == null} means no counterexample was found in {@code runs} cases. */
    public record Result<T>(int runs, Failure<T> failure) {
        public boolean passed() {
            return failure == null;
        }
    }

    public static long caseSeed(long seed, int caseIndex) {
        return seed * 0x9E3779B97F4A7C15L + caseIndex;
    }

    public static <T> T generateCase(long caseSeed, Generator<T> generator) {
        return generator.generate(new SplittableRandom(caseSeed));
    }

    public static <T> Result<T> check(
            long seed, int runs, Generator<T> generator, Shrinker<T> shrinker, Predicate<T> property) {
        Objects.requireNonNull(generator);
        for (int i = 0; i < runs; i++) {
            long caseSeed = caseSeed(seed, i);
            T value = generateCase(caseSeed, generator);
            String reason = failureReason(property, value);
            if (reason != null) {
                int[] steps = new int[1];
                T shrunk = shrink(value, shrinker, property, steps);
                return new Result<>(i + 1, new Failure<>(i, caseSeed, value, shrunk, steps[0], reason));
            }
        }
        return new Result<>(runs, null);
    }

    private static <T> String failureReason(Predicate<T> property, T value) {
        try {
            return property.test(value) ? null : "property returned false";
        } catch (RuntimeException e) {
            return "property threw " + e;
        }
    }

    private static <T> T shrink(T start, Shrinker<T> shrinker, Predicate<T> property, int[] steps) {
        T current = start;
        boolean progress = true;
        while (progress && steps[0] < 10_000) {
            progress = false;
            for (T candidate : shrinker.candidates(current)) {
                if (failureReason(property, candidate) != null) {
                    current = candidate;
                    steps[0]++;
                    progress = true;
                    break;
                }
            }
        }
        return current;
    }
}
