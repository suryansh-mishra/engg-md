package lld.m02.recordsenumsandsealedtypes;

/**
 * Turns commands into audit lines with an exhaustive pattern {@code switch}. No
 * {@code default}: adding a variant to {@link Command} makes this method fail to compile,
 * which is the check the sealed hierarchy buys. Stateless; thread-safe.
 */
public final class CommandAudit {

    private CommandAudit() {}

    public static String describe(Command command) {
        return switch (command) {
            case Command.Open open -> "open " + open.accountId();
            case Command.Deposit deposit -> "deposit " + deposit.amountCents() + " cents to " + deposit.accountId();
            case Command.Close close -> "close " + close.accountId();
        };
    }

    /** Record deconstruction pattern (final in Java 21). */
    public static long depositedCents(Command command) {
        return switch (command) {
            case Command.Deposit(String accountId, long amountCents) -> amountCents;
            case Command.Open open -> 0L;
            case Command.Close close -> 0L;
        };
    }
}
