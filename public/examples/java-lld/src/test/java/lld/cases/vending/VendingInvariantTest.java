package lld.cases.vending;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lld.cases.vending.Dispenser.DispenseFailedException;
import lld.cases.vending.Dispenser.DispenseUncertainException;
import lld.cases.vending.VendingMachine.SlotSpec;
import lld.cases.vending.VendingMachine.State;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class VendingInvariantTest {
    private static final Coin C5 = VendingMachineTest.C5;
    private static final Coin C10 = VendingMachineTest.C10;
    private static final Coin C25 = VendingMachineTest.C25;
    private static final Coin C100 = VendingMachineTest.C100;

    /** Random hardware: delivered 70%, known failure 15%, unknown outcome 15%. */
    private static Dispenser randomHardware(Random random) {
        return slot -> {
            int roll = random.nextInt(100);
            if (roll >= 85) {
                throw new DispenseUncertainException("sensor timeout");
            }
            if (roll >= 70) {
                throw new DispenseFailedException("jam");
            }
        };
    }

    @Test
    void randomCommandSequencesNeverBreakConservationOrStock() {
        for (long seed : new long[] {1L, 2L, 3L, 20261025L}) {
            Random random = new Random(seed);
            Coins floatCoins = VendingMachineTest.coins(C5, 3, C10, 3, C25, 3);
            ChangeMaker changeMaker = new MinCoinChangeMaker();
            VendingMachine machine = new VendingMachine(
                    Set.of(C5, C10, C25, C100),
                    400,
                    Map.of("A1", new SlotSpec("cola", 150, 20), "B1", new SlotSpec("chips", 65, 20), "C1", new SlotSpec("gum", 70, 20)),
                    floatCoins,
                    randomHardware(random),
                    changeMaker);
            Coin[] coinChoices = {C5, C10, C25, C100};
            String[] slots = {"A1", "B1", "C1", "Z9"};
            long paidOut = 0;
            Map<String, Integer> seen = new TreeMap<>();
            for (int step = 0; step < 4_000; step++) {
                Outcome outcome;
                switch (random.nextInt(4)) {
                    case 0 -> {
                        outcome = machine.insertCoin(coinChoices[random.nextInt(coinChoices.length)]);
                    }
                    case 1 -> outcome = machine.select(slots[random.nextInt(slots.length)]);
                    case 2 -> outcome = machine.cancel();
                    default -> outcome = machine.resolveFault(random.nextBoolean());
                }
                paidOut += paidOutBy(outcome);
                seen.merge(outcome.getClass().getSimpleName(), 1, Integer::sum);
                Ledger ledger = machine.ledger();
                String context = "seed " + seed + " step " + step + " " + outcome;
                assertTrue(ledger.balanced(), context);
                assertEquals(ledger.returned(), paidOut, context);
                assertEquals(floatCoins.value() + ledger.inserted() - ledger.returned(), machine.coinsHeldValue(), context);
                for (String slot : new String[] {"A1", "B1", "C1"}) {
                    assertTrue(machine.quantity(slot) >= 0, context);
                }
                if (machine.state() == State.IDLE) {
                    assertEquals(0, ledger.credit(), context);
                    assertEquals(0, ledger.escrow(), context);
                }
            }
            for (String kind : new String[] {"Sold", "Refunded", "Held", "Resolved", "Rejected", "Credited"}) {
                assertTrue(seen.getOrDefault(kind, 0) > 0, "seed " + seed + " never produced " + kind + ": " + seen);
            }
        }
    }

    private static long paidOutBy(Outcome outcome) {
        return switch (outcome) {
            case Outcome.Sold sold -> sold.change().value();
            case Outcome.Refunded refunded -> refunded.coins().value();
            case Outcome.Resolved resolved -> resolved.paidOut().value();
            case Outcome.Credited credited -> 0;
            case Outcome.Held held -> 0;
            case Outcome.Rejected rejected -> 0;
        };
    }

    @RepeatedTest(50)
    void commandsFromTwoThreadsAreSerializedAndNoCoinIsLost() throws Exception {
        VendingMachine machine = new VendingMachine(
                Set.of(C5, C10, C25, C100),
                100_000,
                Map.of("A1", new SlotSpec("cola", 150, 1)),
                Coins.empty(),
                slot -> {
                },
                new MinCoinChangeMaker());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int worker = 0; worker < 2; worker++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < 500; i++) {
                        machine.insertCoin(C5);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(new Ledger(5_000, 0, 0, 0, 5_000), machine.ledger());
        assertEquals(5_000, machine.coinsHeldValue());
    }
}
