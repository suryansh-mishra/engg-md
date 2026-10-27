package lld.m10.modelbasedanddifferentialtesting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.function.Function;
import lld.m10.modelbasedanddifferentialtesting.demo.StaleRecencyLruCache;
import org.junit.jupiter.api.Test;

class DifferentialLruTest {
    private static final int SEQUENCES = 10_000;
    private static final int COMMANDS_PER_SEQUENCE = 40;
    private static final long SEED = 7_654_321L;

    enum Kind { GET, PUT, REMOVE }

    record Command(Kind kind, int key, int value) {}

    /** Common surface so the same script drives the real cache, the mutant and the model. */
    interface Subject {
        Optional<Integer> get(int key);
        Optional<Integer> put(int key, int value);
        boolean remove(int key);
        int size();
    }

    record Sequence(int capacity, List<Command> commands) {}

    static Sequence generate(long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        int capacity = 1 + random.nextInt(5);
        List<Command> commands = new ArrayList<>();
        for (int i = 0; i < COMMANDS_PER_SEQUENCE; i++) {
            int roll = random.nextInt(10);
            Kind kind = roll < 4 ? Kind.GET : roll < 8 ? Kind.PUT : Kind.REMOVE;
            commands.add(new Command(kind, random.nextInt(8), random.nextInt(1000)));
        }
        return new Sequence(capacity, commands);
    }

    static Subject real(int capacity) {
        LruCache cache = new LruCache(capacity);
        return new Subject() {
            public Optional<Integer> get(int key) { return cache.get(key); }
            public Optional<Integer> put(int key, int value) { return cache.put(key, value); }
            public boolean remove(int key) { return cache.remove(key); }
            public int size() { return cache.size(); }
        };
    }

    static Subject mutant(int capacity) {
        StaleRecencyLruCache cache = new StaleRecencyLruCache(capacity);
        return new Subject() {
            public Optional<Integer> get(int key) { return cache.get(key); }
            public Optional<Integer> put(int key, int value) { return cache.put(key, value); }
            public boolean remove(int key) { return cache.remove(key); }
            public int size() { return cache.size(); }
        };
    }

    static Subject model(int capacity) {
        NaiveLruModel model = new NaiveLruModel(capacity);
        return new Subject() {
            public Optional<Integer> get(int key) { return model.get(key); }
            public Optional<Integer> put(int key, int value) { return model.put(key, value); }
            public boolean remove(int key) { return model.remove(key); }
            public int size() { return model.size(); }
        };
    }

    /** Index of the first command whose observable result differs from the model, or -1. */
    static int firstDivergence(Sequence sequence, Function<Integer, Subject> subjectFactory) {
        Subject subject = subjectFactory.apply(sequence.capacity());
        Subject model = model(sequence.capacity());
        for (int i = 0; i < sequence.commands().size(); i++) {
            Command c = sequence.commands().get(i);
            Object actual;
            Object expected;
            switch (c.kind()) {
                case GET -> { actual = subject.get(c.key()); expected = model.get(c.key()); }
                case PUT -> { actual = subject.put(c.key(), c.value()); expected = model.put(c.key(), c.value()); }
                default -> { actual = subject.remove(c.key()); expected = model.remove(c.key()); }
            }
            if (!actual.equals(expected) || subject.size() != model.size()) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void realCacheAgreesWithTheModelOnTenThousandSeededSequences() {
        int executedCommands = 0;
        for (int i = 0; i < SEQUENCES; i++) {
            long seed = SEED + i;
            Sequence sequence = generate(seed);
            int divergence = firstDivergence(sequence, DifferentialLruTest::real);
            assertEquals(-1, divergence, "seed " + seed + " diverged at command " + divergence + " of " + sequence);
            executedCommands += sequence.commands().size();
        }
        assertEquals(SEQUENCES * COMMANDS_PER_SEQUENCE, executedCommands);
    }

    @Test
    void theStaleRecencyMutantIsCaughtAndTheFailingSeedReplaysDeterministically() {
        int detected = 0;
        long firstSeed = -1;
        int firstAt = -1;
        for (int i = 0; i < SEQUENCES; i++) {
            long seed = SEED + i;
            int divergence = firstDivergence(generate(seed), DifferentialLruTest::mutant);
            if (divergence >= 0) {
                detected++;
                if (firstSeed < 0) {
                    firstSeed = seed;
                    firstAt = divergence;
                }
            }
        }
        // Observed on JDK 21.0.13: 4462 of 10,000. The bound is deliberately loose; it only has to prove detection is not rare.
        assertTrue(detected > SEQUENCES / 10, "mutant detected in only " + detected + " sequences");
        assertNotNull(generate(firstSeed));
        assertEquals(firstAt, firstDivergence(generate(firstSeed), DifferentialLruTest::mutant));
    }

    @Test
    void aHandWrittenScriptShowsWhyTheMutantLooksPlausibleUntilARecencyReadMatters() {
        // Writes only: insertion order equals recency order, so the mutant agrees with the model.
        Sequence writesOnly = new Sequence(2, List.of(
                new Command(Kind.PUT, 1, 10), new Command(Kind.PUT, 2, 20), new Command(Kind.PUT, 3, 30)));
        assertEquals(-1, firstDivergence(writesOnly, DifferentialLruTest::mutant));

        // A read of key 1 makes it most recent; the real cache evicts 2, the mutant evicts 1.
        Sequence readThenInsert = new Sequence(2, List.of(
                new Command(Kind.PUT, 1, 10), new Command(Kind.PUT, 2, 20),
                new Command(Kind.GET, 1, 0), new Command(Kind.PUT, 3, 30)));
        assertEquals(3, firstDivergence(readThenInsert, DifferentialLruTest::mutant));
        assertEquals(-1, firstDivergence(readThenInsert, DifferentialLruTest::real));
    }

    @Test
    void lruCacheRejectsNonPositiveCapacity() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> new LruCache(0));
    }
}
