package lld.m10.propertybasedtestsforinvariants;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.random.RandomGenerator;
import lld.m10.propertybasedtestsforinvariants.Properties.Failure;
import lld.m10.propertybasedtestsforinvariants.Properties.Result;
import lld.m10.propertybasedtestsforinvariants.demo.DroppingAllocator;
import org.junit.jupiter.api.Test;

class PropertyTest {
    private static final long SEED = 20_240_607L;

    record AllocationCase(long total, List<Integer> ratios) {}

    static AllocationCase generateAllocation(RandomGenerator random) {
        long total = random.nextLong(0, 1_000_000_000L);
        int parts = random.nextInt(1, 9);
        List<Integer> ratios = new ArrayList<>();
        for (int i = 0; i < parts; i++) {
            ratios.add(random.nextInt(1, 101));
        }
        return new AllocationCase(total, ratios);
    }

    static List<AllocationCase> shrinkAllocation(AllocationCase value) {
        List<AllocationCase> candidates = new ArrayList<>();
        if (value.total() > 0) {
            candidates.add(new AllocationCase(value.total() / 2, value.ratios()));
            candidates.add(new AllocationCase(value.total() - 1, value.ratios()));
        }
        if (value.ratios().size() > 1) {
            for (int i = 0; i < value.ratios().size(); i++) {
                List<Integer> without = new ArrayList<>(value.ratios());
                without.remove(i);
                candidates.add(new AllocationCase(value.total(), without));
            }
        }
        for (int i = 0; i < value.ratios().size(); i++) {
            int ratio = value.ratios().get(i);
            if (ratio > 1) {
                List<Integer> smaller = new ArrayList<>(value.ratios());
                smaller.set(i, Math.max(1, ratio / 2));
                candidates.add(new AllocationCase(value.total(), smaller));
                List<Integer> minusOne = new ArrayList<>(value.ratios());
                minusOne.set(i, ratio - 1);
                candidates.add(new AllocationCase(value.total(), minusOne));
            }
        }
        return candidates;
    }

    private static long sum(List<Long> shares) {
        return shares.stream().mapToLong(Long::longValue).sum();
    }

    @Test
    void allocationConservesTheTotalAndStaysWithinOneUnitOfTheExactShare() {
        Result<AllocationCase> result = Properties.check(SEED, 5_000, PropertyTest::generateAllocation, PropertyTest::shrinkAllocation, c -> {
            List<Long> shares = Allocator.allocate(c.total(), c.ratios());
            long ratioSum = c.ratios().stream().mapToLong(Integer::longValue).sum();
            if (sum(shares) != c.total() || shares.size() != c.ratios().size()) {
                return false;
            }
            for (int i = 0; i < shares.size(); i++) {
                long floor = c.total() * c.ratios().get(i) / ratioSum;
                if (shares.get(i) < floor || shares.get(i) > floor + 1) {
                    return false;
                }
            }
            return true;
        });
        assertTrue(result.passed(), String.valueOf(result.failure()));
        assertEquals(5_000, result.runs());
    }

    @Test
    void equalRatiosNeverDifferByMoreThanOneUnit() {
        Result<AllocationCase> result = Properties.check(SEED, 5_000, PropertyTest::generateAllocation, PropertyTest::shrinkAllocation, c -> {
            List<Integer> equal = Collections.nCopies(c.ratios().size(), c.ratios().get(0));
            List<Long> shares = Allocator.allocate(c.total(), equal);
            return Collections.max(shares) - Collections.min(shares) <= 1;
        });
        assertTrue(result.passed(), String.valueOf(result.failure()));
    }

    @Test
    void brokenAllocatorIsCaughtShrunkToTheSmallestCaseAndReplayableFromItsSeed() {
        Result<AllocationCase> result = Properties.check(SEED, 5_000, PropertyTest::generateAllocation, PropertyTest::shrinkAllocation,
                c -> sum(DroppingAllocator.allocate(c.total(), c.ratios())) == c.total());
        assertTrue(!result.passed());
        Failure<AllocationCase> failure = result.failure();
        assertEquals(new AllocationCase(1, List.of(1, 1)), failure.shrunk());
        assertEquals(failure.original(), Properties.generateCase(failure.caseSeed(), PropertyTest::generateAllocation));

        Result<AllocationCase> again = Properties.check(SEED, 5_000, PropertyTest::generateAllocation, PropertyTest::shrinkAllocation,
                c -> sum(DroppingAllocator.allocate(c.total(), c.ratios())) == c.total());
        assertEquals(failure, again.failure());
    }

    @Test
    void anExampleThatLooksFineMissesTheBugThatTheGeneratorFinds() {
        assertEquals(100L, sum(DroppingAllocator.allocate(100, List.of(1, 1))));
        assertEquals(100L, sum(DroppingAllocator.allocate(100, List.of(1, 3))));
        assertEquals(99L, sum(DroppingAllocator.allocate(100, List.of(1, 1, 1))));
    }

    @Test
    void moneyFormatParseRoundTripsAndAdditionCommutes() {
        Result<Money> roundTrip = Properties.check(SEED, 5_000,
                r -> new Money(r.nextLong(-1_000_000_000_000_000L, 1_000_000_000_000_000L), "USD"),
                m -> List.of(), m -> Money.parse(m.format()).equals(m));
        assertTrue(roundTrip.passed(), String.valueOf(roundTrip.failure()));

        Result<Money[]> commutes = Properties.check(SEED + 1, 5_000,
                r -> new Money[] {
                    new Money(r.nextLong(-1_000_000_000_000L, 1_000_000_000_000L), "EUR"),
                    new Money(r.nextLong(-1_000_000_000_000L, 1_000_000_000_000L), "EUR")
                },
                p -> List.of(), p -> p[0].plus(p[1]).equals(p[1].plus(p[0])));
        assertTrue(commutes.passed());
        assertThrows(IllegalArgumentException.class, () -> new Money(1, "USD").plus(new Money(1, "EUR")));
    }

    record Command(boolean reserve, int quantity) {}

    @Test
    void ledgerKeepsItsInvariantAcrossRandomCommandSequences() {
        Result<List<Command>> result = Properties.check(SEED, 5_000,
                r -> {
                    int length = r.nextInt(1, 41);
                    List<Command> commands = new ArrayList<>();
                    for (int i = 0; i < length; i++) {
                        commands.add(new Command(r.nextBoolean(), r.nextInt(1, 8)));
                    }
                    return commands;
                },
                commands -> commands.size() > 1 ? List.of(commands.subList(0, commands.size() / 2), commands.subList(1, commands.size())) : List.of(),
                commands -> {
                    ReservationLedger ledger = new ReservationLedger(10);
                    for (Command c : commands) {
                        if (c.reserve()) {
                            ledger.reserve(c.quantity());
                        } else if (c.quantity() <= ledger.held()) {
                            ledger.release(c.quantity());
                        } else {
                            assertThrows(IllegalArgumentException.class, () -> ledger.release(c.quantity()));
                        }
                        if (ledger.held() < 0 || ledger.held() > ledger.capacity()
                                || ledger.held() + ledger.available() != ledger.capacity()) {
                            return false;
                        }
                    }
                    return true;
                });
        assertTrue(result.passed(), String.valueOf(result.failure()));
        assertNull(result.failure());
        assertNotNull(result);
    }
}
