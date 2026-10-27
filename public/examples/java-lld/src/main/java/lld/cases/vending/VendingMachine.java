package lld.cases.vending;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lld.cases.vending.Dispenser.DispenseFailedException;
import lld.cases.vending.Dispenser.DispenseUncertainException;
import lld.cases.vending.Outcome.Reason;
import lld.cases.vending.Outcome.RefundReason;

/**
 * Single-user vending machine: coins in, one selection, item and change out.
 *
 * <p>States: {@code IDLE} (no credit), {@code CREDITED} (coins inserted, no sale yet) and {@code FAULT}
 * (a dispense had an unknown outcome; money is held in escrow until an operator resolves it).
 *
 * <p>Thread safety: every public method is {@code synchronized} on the machine, so commands are
 * serialized, which matches the single-user stance. The {@link Dispenser} is called while the monitor
 * is held, deliberately: no other command may observe a half-finished sale.
 *
 * <p>Failure atomicity for {@code select}: everything that can be refused or that can throw in our own
 * code (validation, change plan) runs before the dispenser is called, and the commit after a confirmed
 * drop only reassigns fields. A dispenser failure therefore never leaves stock, coins or ledger changed.
 */
public final class VendingMachine {
    public enum State {
        IDLE,
        CREDITED,
        FAULT
    }

    /** Catalog entry: display name, price in cents and initial stock. */
    public record SlotSpec(String name, long price, int quantity) {
        public SlotSpec {
            if (price <= 0 || quantity < 0) {
                throw new IllegalArgumentException("price must be positive and quantity non-negative");
            }
        }
    }

    private record PendingSale(String slot, long price, Coins inserted, Coins change) {
    }

    private final Set<Coin> accepted;
    private final long maxCredit;
    private final Map<String, SlotSpec> catalog;
    private final Dispenser dispenser;
    private final ChangeMaker changeMaker;

    // All fields below are guarded by this.
    private final Map<String, Integer> quantities = new HashMap<>();
    private State state = State.IDLE;
    private Coins stock;
    private Coins session = Coins.empty();
    private PendingSale pending;
    private long inserted;
    private long revenue;
    private long returned;

    public VendingMachine(Set<Coin> accepted, long maxCredit, Map<String, SlotSpec> catalog, Coins floatCoins,
            Dispenser dispenser, ChangeMaker changeMaker) {
        if (maxCredit <= 0 || maxCredit > MinCoinChangeMaker.MAX_AMOUNT) {
            throw new IllegalArgumentException("maxCredit out of range: " + maxCredit);
        }
        for (Coin coin : floatCoins.counts().keySet()) {
            if (!accepted.contains(coin)) {
                throw new IllegalArgumentException("float contains unsupported coin " + coin);
            }
        }
        this.accepted = Set.copyOf(accepted);
        this.maxCredit = maxCredit;
        this.catalog = Map.copyOf(catalog);
        this.stock = floatCoins;
        this.dispenser = dispenser;
        this.changeMaker = changeMaker;
        catalog.forEach((code, spec) -> quantities.put(code, spec.quantity()));
    }

    public synchronized Outcome insertCoin(Coin coin) {
        if (state == State.FAULT) {
            return new Outcome.Rejected(Reason.OUT_OF_SERVICE);
        }
        if (!accepted.contains(coin)) {
            return new Outcome.Rejected(Reason.UNSUPPORTED_COIN);
        }
        if (session.value() + coin.cents() > maxCredit) {
            return new Outcome.Rejected(Reason.CREDIT_LIMIT);
        }
        session = session.plus(coin);
        inserted += coin.cents();
        state = State.CREDITED;
        return new Outcome.Credited(session.value());
    }

    public synchronized Outcome select(String slot) {
        if (state == State.FAULT) {
            return new Outcome.Rejected(Reason.OUT_OF_SERVICE);
        }
        if (state == State.IDLE) {
            return new Outcome.Rejected(Reason.NO_CREDIT);
        }
        SlotSpec spec = catalog.get(slot);
        if (spec == null) {
            return new Outcome.Rejected(Reason.UNKNOWN_SLOT);
        }
        if (quantities.get(slot) == 0) {
            return new Outcome.Rejected(Reason.SOLD_OUT);
        }
        long credit = session.value();
        if (credit < spec.price()) {
            return new Outcome.Rejected(Reason.INSUFFICIENT_CREDIT);
        }
        Coins pool = stock.plus(session);
        Optional<Coins> plan = changeMaker.makeChange(credit - spec.price(), pool);
        if (plan.isEmpty()) {
            return new Outcome.Rejected(Reason.CANNOT_MAKE_CHANGE);
        }
        Coins change = plan.get();
        requireValidPlan(change, credit - spec.price(), pool);

        PendingSale sale = new PendingSale(slot, spec.price(), session, change);
        try {
            dispenser.dispense(slot);
        } catch (DispenseFailedException e) {
            return refundSession(RefundReason.DISPENSE_FAILED);
        } catch (DispenseUncertainException e) {
            return hold(sale);
        } catch (RuntimeException e) {
            hold(sale);
            throw e;
        }
        return commitSale(sale);
    }

    public synchronized Outcome cancel() {
        if (state == State.FAULT) {
            return new Outcome.Rejected(Reason.OUT_OF_SERVICE);
        }
        if (state == State.IDLE) {
            return new Outcome.Rejected(Reason.NO_CREDIT);
        }
        return refundSession(RefundReason.CANCELLED);
    }

    /**
     * Operator action after a {@link Outcome.Held}: states whether the item was physically delivered.
     * If delivered the sale completes and change is paid out; otherwise the inserted coins are refunded.
     */
    public synchronized Outcome resolveFault(boolean itemWasDelivered) {
        if (state != State.FAULT) {
            return new Outcome.Rejected(Reason.NO_FAULT);
        }
        PendingSale sale = pending;
        pending = null;
        if (itemWasDelivered) {
            Outcome.Sold sold = (Outcome.Sold) commitSale(sale);
            return new Outcome.Resolved(true, sold.change());
        }
        returned += sale.inserted().value();
        state = State.IDLE;
        return new Outcome.Resolved(false, sale.inserted());
    }

    public synchronized State state() {
        return state;
    }

    public synchronized int quantity(String slot) {
        Integer quantity = quantities.get(slot);
        if (quantity == null) {
            throw new IllegalArgumentException("unknown slot " + slot);
        }
        return quantity;
    }

    public synchronized Ledger ledger() {
        long escrow = pending == null ? 0 : pending.inserted().value();
        return new Ledger(inserted, revenue, returned, escrow, session.value());
    }

    /** Value in cents of every coin physically inside the machine: stock, open session and escrow. */
    public synchronized long coinsHeldValue() {
        long escrow = pending == null ? 0 : pending.inserted().value();
        return stock.value() + session.value() + escrow;
    }

    public synchronized Coins coinStock() {
        return stock;
    }

    private Outcome refundSession(RefundReason reason) {
        Coins refund = session;
        returned += refund.value();
        session = Coins.empty();
        state = State.IDLE;
        return new Outcome.Refunded(refund, reason);
    }

    private Outcome hold(PendingSale sale) {
        pending = sale;
        session = Coins.empty();
        state = State.FAULT;
        return new Outcome.Held(sale.inserted().value());
    }

    private Outcome commitSale(PendingSale sale) {
        stock = stock.plus(sale.inserted()).minus(sale.change());
        quantities.merge(sale.slot(), -1, Integer::sum);
        revenue += sale.price();
        returned += sale.change().value();
        session = Coins.empty();
        state = State.IDLE;
        return new Outcome.Sold(sale.slot(), sale.price(), sale.change());
    }

    private static void requireValidPlan(Coins change, long expectedValue, Coins pool) {
        if (change.value() != expectedValue) {
            throw new IllegalStateException("change maker returned " + change.value() + " for " + expectedValue);
        }
        for (Map.Entry<Coin, Integer> entry : change.counts().entrySet()) {
            if (entry.getValue() > pool.count(entry.getKey())) {
                throw new IllegalStateException("change maker used coins that are not available");
            }
        }
    }
}
