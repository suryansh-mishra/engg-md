package lld.cases.vending;

/** Result of one machine command. Commands that cannot proceed return {@link Rejected}; they never throw. */
public sealed interface Outcome {
    /** A coin was accepted; total credit now {@code credit} cents. */
    record Credited(long credit) implements Outcome {
    }

    /** The item was delivered and {@code change} was returned. */
    record Sold(String slot, long price, Coins change) implements Outcome {
    }

    /** The session ended without a sale and the original coins were returned. */
    record Refunded(Coins coins, RefundReason reason) implements Outcome {
    }

    /**
     * The dispenser could not say whether the item dropped. The inserted money is held in escrow and the
     * machine is out of service until an operator calls {@code resolveFault}.
     */
    record Held(long escrowCents) implements Outcome {
    }

    /** An operator settled a held transaction. {@code paidOut} is the change (delivered) or the refund (not delivered). */
    record Resolved(boolean delivered, Coins paidOut) implements Outcome {
    }

    /** The command is not allowed or not possible. Nothing changed; a rejected coin stays with the caller. */
    record Rejected(Reason reason) implements Outcome {
    }

    enum RefundReason {
        CANCELLED,
        DISPENSE_FAILED
    }

    enum Reason {
        NO_CREDIT,
        UNSUPPORTED_COIN,
        CREDIT_LIMIT,
        UNKNOWN_SLOT,
        SOLD_OUT,
        INSUFFICIENT_CREDIT,
        CANNOT_MAKE_CHANGE,
        OUT_OF_SERVICE,
        NO_FAULT
    }
}
