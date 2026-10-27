package lld.m02.recordsenumsandsealedtypes;

/**
 * A closed set of commands. Because the interface is sealed and all variants are declared in
 * this file, a {@code switch} over {@code Command} with no {@code default} branch is checked
 * for exhaustiveness by the compiler. Every variant is an immutable record.
 */
public sealed interface Command {

    record Open(String accountId) implements Command {
        public Open {
            requireText(accountId, "accountId");
        }
    }

    /** Amount in minor units (cents); never a floating-point type. */
    record Deposit(String accountId, long amountCents) implements Command {
        public Deposit {
            requireText(accountId, "accountId");
            if (amountCents <= 0) {
                throw new IllegalArgumentException("amountCents must be positive: " + amountCents);
            }
        }
    }

    record Close(String accountId) implements Command {
        public Close {
            requireText(accountId, "accountId");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
