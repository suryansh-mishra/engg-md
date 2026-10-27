package lld.cases.vending;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import lld.cases.vending.Outcome.Reason;
import lld.cases.vending.Outcome.RefundReason;
import lld.cases.vending.ScriptedDispenser.Result;
import lld.cases.vending.VendingMachine.SlotSpec;
import lld.cases.vending.VendingMachine.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class VendingMachineTest {
    static final Coin C5 = new Coin(5);
    static final Coin C10 = new Coin(10);
    static final Coin C25 = new Coin(25);
    static final Coin C100 = new Coin(100);

    static Coins coins(Object... pairs) {
        TreeMap<Coin, Integer> map = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((Coin) pairs[i], (Integer) pairs[i + 1]);
        }
        return new Coins(map);
    }

    static VendingMachine machine(ScriptedDispenser dispenser, ChangeMaker changeMaker, Coins floatCoins) {
        return new VendingMachine(
                Set.of(C5, C10, C25, C100),
                500,
                Map.of("A1", new SlotSpec("cola", 150, 2), "B1", new SlotSpec("chips", 65, 1), "C1", new SlotSpec("gum", 70, 5)),
                floatCoins,
                dispenser,
                changeMaker);
    }

    static VendingMachine machine(ScriptedDispenser dispenser) {
        return machine(dispenser, new MinCoinChangeMaker(), coins(C5, 4, C10, 4, C25, 4));
    }

    static String describe(Outcome outcome) {
        return switch (outcome) {
            case Outcome.Credited credited -> "Credited";
            case Outcome.Sold sold -> "Sold";
            case Outcome.Refunded refunded -> "Refunded:" + refunded.reason();
            case Outcome.Held held -> "Held";
            case Outcome.Resolved resolved -> "Resolved:" + resolved.delivered();
            case Outcome.Rejected rejected -> "Rejected:" + rejected.reason();
        };
    }

    enum Event {
        INSERT_25,
        SELECT_A1,
        CANCEL,
        RESOLVE_DELIVERED,
        RESOLVE_NOT_DELIVERED
    }

    enum Setup {
        IDLE,
        CREDITED_LOW,
        CREDITED_ENOUGH,
        FAULT
    }

    static VendingMachine inState(Setup setup) {
        VendingMachine machine = machine(new ScriptedDispenser().plan(Result.UNCERTAIN));
        switch (setup) {
            case IDLE -> {
            }
            case CREDITED_LOW -> machine.insertCoin(C25);
            case CREDITED_ENOUGH -> {
                machine.insertCoin(C100);
                machine.insertCoin(C100);
            }
            case FAULT -> {
                machine.insertCoin(C100);
                machine.insertCoin(C100);
                assertEquals("Held", describe(machine.select("A1")));
            }
        }
        return machine;
    }

    static Outcome apply(VendingMachine machine, Event event) {
        return switch (event) {
            case INSERT_25 -> machine.insertCoin(C25);
            case SELECT_A1 -> machine.select("A1");
            case CANCEL -> machine.cancel();
            case RESOLVE_DELIVERED -> machine.resolveFault(true);
            case RESOLVE_NOT_DELIVERED -> machine.resolveFault(false);
        };
    }

    static Stream<Arguments> transitionMatrix() {
        return Stream.of(
                Arguments.of(Setup.IDLE, Event.INSERT_25, "Credited", State.CREDITED),
                Arguments.of(Setup.IDLE, Event.SELECT_A1, "Rejected:NO_CREDIT", State.IDLE),
                Arguments.of(Setup.IDLE, Event.CANCEL, "Rejected:NO_CREDIT", State.IDLE),
                Arguments.of(Setup.IDLE, Event.RESOLVE_DELIVERED, "Rejected:NO_FAULT", State.IDLE),
                Arguments.of(Setup.IDLE, Event.RESOLVE_NOT_DELIVERED, "Rejected:NO_FAULT", State.IDLE),
                Arguments.of(Setup.CREDITED_LOW, Event.INSERT_25, "Credited", State.CREDITED),
                Arguments.of(Setup.CREDITED_LOW, Event.SELECT_A1, "Rejected:INSUFFICIENT_CREDIT", State.CREDITED),
                Arguments.of(Setup.CREDITED_LOW, Event.CANCEL, "Refunded:CANCELLED", State.IDLE),
                Arguments.of(Setup.CREDITED_LOW, Event.RESOLVE_DELIVERED, "Rejected:NO_FAULT", State.CREDITED),
                Arguments.of(Setup.CREDITED_LOW, Event.RESOLVE_NOT_DELIVERED, "Rejected:NO_FAULT", State.CREDITED),
                Arguments.of(Setup.CREDITED_ENOUGH, Event.INSERT_25, "Credited", State.CREDITED),
                Arguments.of(Setup.CREDITED_ENOUGH, Event.SELECT_A1, "Held", State.FAULT),
                Arguments.of(Setup.CREDITED_ENOUGH, Event.CANCEL, "Refunded:CANCELLED", State.IDLE),
                Arguments.of(Setup.CREDITED_ENOUGH, Event.RESOLVE_DELIVERED, "Rejected:NO_FAULT", State.CREDITED),
                Arguments.of(Setup.CREDITED_ENOUGH, Event.RESOLVE_NOT_DELIVERED, "Rejected:NO_FAULT", State.CREDITED),
                Arguments.of(Setup.FAULT, Event.INSERT_25, "Rejected:OUT_OF_SERVICE", State.FAULT),
                Arguments.of(Setup.FAULT, Event.SELECT_A1, "Rejected:OUT_OF_SERVICE", State.FAULT),
                Arguments.of(Setup.FAULT, Event.CANCEL, "Rejected:OUT_OF_SERVICE", State.FAULT),
                Arguments.of(Setup.FAULT, Event.RESOLVE_DELIVERED, "Resolved:true", State.IDLE),
                Arguments.of(Setup.FAULT, Event.RESOLVE_NOT_DELIVERED, "Resolved:false", State.IDLE));
    }

    @ParameterizedTest(name = "{0} + {1} -> {2}, {3}")
    @MethodSource("transitionMatrix")
    void everyStateEventPairBehavesAsTabulated(Setup setup, Event event, String expectedOutcome, State expectedState) {
        VendingMachine machine = inState(setup);
        Ledger before = machine.ledger();
        long heldBefore = machine.coinsHeldValue();
        Coins stockBefore = machine.coinStock();

        Outcome outcome = apply(machine, event);

        assertEquals(expectedOutcome, describe(outcome));
        assertEquals(expectedState, machine.state());
        assertTrue(machine.ledger().balanced());
        if (expectedOutcome.startsWith("Rejected")) {
            assertEquals(before, machine.ledger(), "a rejected command must not change money");
            assertEquals(heldBefore, machine.coinsHeldValue());
            assertEquals(stockBefore, machine.coinStock());
        }
    }

    @Test
    void saleDeliversTheItemAndReturnsExactChangeFromStock() {
        ScriptedDispenser dispenser = new ScriptedDispenser();
        VendingMachine machine = machine(dispenser);
        machine.insertCoin(C100);
        machine.insertCoin(C100);

        Outcome outcome = machine.select("A1");

        assertEquals(new Outcome.Sold("A1", 150, coins(C25, 2)), outcome);
        assertEquals(State.IDLE, machine.state());
        assertEquals(1, machine.quantity("A1"));
        assertEquals(java.util.List.of("A1"), dispenser.calls());
        assertEquals(new Ledger(200, 150, 50, 0, 0), machine.ledger());
        assertEquals(coins(C5, 4, C10, 4, C25, 2, C100, 2), machine.coinStock());
    }

    @Test
    void coinsInsertedForTheSaleCanBePaidBackAsChange() {
        VendingMachine machine = machine(new ScriptedDispenser(), new MinCoinChangeMaker(), Coins.empty());
        for (Coin coin : new Coin[] {C25, C25, C10, C10, C5}) {
            machine.insertCoin(coin);
        }

        assertEquals(new Outcome.Sold("B1", 65, coins(C10, 1)), machine.select("B1"));
        assertEquals(coins(C5, 1, C10, 1, C25, 2), machine.coinStock());
        assertEquals(new Ledger(75, 65, 10, 0, 0), machine.ledger());
    }

    @Test
    void whenChangeCannotBeMadeTheSaleIsRefusedAndTheCustomerKeepsTheirCoinsAfterCancel() {
        ScriptedDispenser dispenser = new ScriptedDispenser();
        VendingMachine machine = machine(dispenser, new MinCoinChangeMaker(), Coins.empty());
        machine.insertCoin(C100);

        assertEquals(new Outcome.Rejected(Reason.CANNOT_MAKE_CHANGE), machine.select("B1"));
        assertEquals(State.CREDITED, machine.state());
        assertTrue(dispenser.calls().isEmpty(), "no dispense attempt when change is impossible");
        assertEquals(new Outcome.Refunded(coins(C100, 1), RefundReason.CANCELLED), machine.cancel());
        assertEquals(Coins.empty(), machine.coinStock());
    }

    @Test
    void theMachineUsesExactChangeMakingWhereGreedyWouldRefuseTheSale() {
        Coins floatCoins = coins(C25, 1, C10, 3);
        VendingMachine exact = machine(new ScriptedDispenser(), new MinCoinChangeMaker(), floatCoins);
        VendingMachine heuristic = machine(new ScriptedDispenser(), new GreedyChangeMaker(), floatCoins);
        for (VendingMachine machine : new VendingMachine[] {exact, heuristic}) {
            machine.insertCoin(C100);
        }

        assertEquals(new Outcome.Sold("C1", 70, coins(C10, 3)), exact.select("C1"));
        assertEquals(new Outcome.Rejected(Reason.CANNOT_MAKE_CHANGE), heuristic.select("C1"));
    }

    @Test
    void aKnownDispenseFailureRefundsTheSameCoinsAndChangesNothingElse() {
        VendingMachine machine = machine(new ScriptedDispenser().plan(Result.FAILED));
        Coins stockBefore = machine.coinStock();
        machine.insertCoin(C100);
        machine.insertCoin(C100);

        Outcome outcome = machine.select("A1");

        assertEquals(new Outcome.Refunded(coins(C100, 2), RefundReason.DISPENSE_FAILED), outcome);
        assertEquals(State.IDLE, machine.state());
        assertEquals(2, machine.quantity("A1"));
        assertEquals(stockBefore, machine.coinStock());
        assertEquals(new Ledger(200, 0, 200, 0, 0), machine.ledger());
    }

    @Test
    void anUnknownDispenseOutcomeHoldsEscrowUntilTheOperatorDecides() {
        VendingMachine machine = machine(new ScriptedDispenser().plan(Result.UNCERTAIN, Result.UNCERTAIN));
        machine.insertCoin(C100);
        machine.insertCoin(C100);

        assertEquals(new Outcome.Held(200), machine.select("A1"));
        assertEquals(State.FAULT, machine.state());
        assertEquals(new Ledger(200, 0, 0, 200, 0), machine.ledger());
        assertEquals(2, machine.quantity("A1"), "stock is not decremented while the outcome is unknown");

        assertEquals(new Outcome.Resolved(true, coins(C25, 2)), machine.resolveFault(true));
        assertEquals(1, machine.quantity("A1"));
        assertEquals(new Ledger(200, 150, 50, 0, 0), machine.ledger());
        assertEquals(State.IDLE, machine.state());

        machine.insertCoin(C100);
        machine.insertCoin(C100);
        assertEquals(new Outcome.Held(200), machine.select("A1"));
        assertEquals(new Outcome.Resolved(false, coins(C100, 2)), machine.resolveFault(false));
        assertEquals(1, machine.quantity("A1"));
        assertEquals(new Ledger(400, 150, 250, 0, 0), machine.ledger());
    }

    @Test
    void anUnexpectedDispenserCrashAlsoHoldsEscrowAndStillPropagates() {
        VendingMachine machine = machine(new ScriptedDispenser().plan(Result.CRASH));
        machine.insertCoin(C100);
        machine.insertCoin(C100);

        assertThrows(IllegalStateException.class, () -> machine.select("A1"));

        assertEquals(State.FAULT, machine.state());
        assertEquals(new Ledger(200, 0, 0, 200, 0), machine.ledger());
    }

    @Test
    void aChangeMakerThatBreaksItsContractIsCaughtBeforeAnyHardwareAction() {
        ChangeMaker lying = (amount, available) -> Optional.of(coins(C100, 5));
        ScriptedDispenser dispenser = new ScriptedDispenser();
        VendingMachine machine = machine(dispenser, lying, coins(C25, 4));
        machine.insertCoin(C100);
        machine.insertCoin(C100);

        assertThrows(IllegalStateException.class, () -> machine.select("A1"));

        assertTrue(dispenser.calls().isEmpty());
        assertEquals(State.CREDITED, machine.state());
        assertEquals(new Ledger(200, 0, 0, 0, 200), machine.ledger());
    }

    @Test
    void soldOutUnsupportedCoinsAndCreditLimitAreRejectedWithoutSideEffects() {
        VendingMachine machine = machine(new ScriptedDispenser());
        assertEquals(new Outcome.Rejected(Reason.UNSUPPORTED_COIN), machine.insertCoin(new Coin(2)));
        for (int i = 0; i < 5; i++) {
            machine.insertCoin(C100);
        }
        assertEquals(new Outcome.Rejected(Reason.CREDIT_LIMIT), machine.insertCoin(C5));
        assertEquals(new Outcome.Rejected(Reason.UNKNOWN_SLOT), machine.select("Z9"));
        assertEquals("Sold", describe(machine.select("B1")));
        machine.insertCoin(C100);
        assertEquals(new Outcome.Rejected(Reason.SOLD_OUT), machine.select("B1"));
        assertTrue(machine.ledger().balanced());
    }

    @Test
    void constructionRejectsFloatCoinsThatTheMachineDoesNotAccept() {
        assertThrows(IllegalArgumentException.class,
                () -> machine(new ScriptedDispenser(), new MinCoinChangeMaker(), coins(new Coin(2), 1)));
    }
}
