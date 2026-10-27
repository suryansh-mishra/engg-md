package lld.m04.umlclassdiagramsandrelationships;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Superclass in a generalization. Subclasses must keep the invariant: the balance is never negative.
 * Amounts are {@link BigDecimal}, never double.
 */
public class Account {

    private BigDecimal balance = BigDecimal.ZERO;

    public final BigDecimal balance() {
        return balance;
    }

    public void deposit(BigDecimal amount) {
        requirePositive(amount);
        balance = balance.add(amount);
    }

    public void withdraw(BigDecimal amount) {
        requirePositive(amount);
        if (amount.compareTo(balance) > 0) {
            throw new IllegalStateException("insufficient funds");
        }
        balance = balance.subtract(amount);
    }

    private static void requirePositive(BigDecimal amount) {
        Objects.requireNonNull(amount, "amount");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
    }
}
