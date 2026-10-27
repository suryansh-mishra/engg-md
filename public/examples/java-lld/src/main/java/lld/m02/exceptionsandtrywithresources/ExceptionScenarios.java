package lld.m02.exceptionsandtrywithresources;

import java.util.List;

/**
 * Small, deterministic exception scenarios. Stateless apart from the event lists supplied
 * by callers; not thread-safe.
 */
public final class ExceptionScenarios {

    private ExceptionScenarios() {}

    /** Two resources: close order is the reverse of the order they were opened. */
    public static void useTwoResources(List<String> events, boolean bodyFails, boolean firstCloseFails) {
        try (LoggedResource first = new LoggedResource("first", events, firstCloseFails);
                LoggedResource second = new LoggedResource("second", events, false)) {
            first.use(false);
            second.use(bodyFails);
        }
    }

    /** Checked exception: the signature forces the caller to deal with it. */
    public static long withdraw(long balanceCents, long amountCents) throws InsufficientFundsException {
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amountCents must be positive: " + amountCents);
        }
        if (amountCents > balanceCents) {
            throw new InsufficientFundsException(amountCents - balanceCents);
        }
        return balanceCents - amountCents;
    }

    /**
     * BROKEN ON PURPOSE: a {@code return} in {@code finally} discards the exception thrown in
     * the {@code try} block. The caller sees a normal result.
     */
    @SuppressWarnings("finally")
    public static String returnFromFinallySwallows() {
        try {
            throw new IllegalStateException("important failure");
        } finally {
            return "looks fine";
        }
    }

    /** Translates a low-level failure and keeps the original as the cause. */
    public static void translate(List<String> events) {
        try {
            throw new NumberFormatException("not a number");
        } catch (NumberFormatException cause) {
            events.add("translating " + cause.getMessage());
            throw new IllegalStateException("could not read amount", cause);
        } finally {
            events.add("finally ran");
        }
    }
}
