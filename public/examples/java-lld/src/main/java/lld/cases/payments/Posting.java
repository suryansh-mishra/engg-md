package lld.cases.payments;

import java.util.Objects;

public record Posting(Account account, Side side, Money amount) {
    public Posting {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(amount, "amount");
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("posting amount must be positive");
        }
    }
}
