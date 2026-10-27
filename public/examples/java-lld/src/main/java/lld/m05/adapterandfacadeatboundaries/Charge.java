package lld.m05.adapterandfacadeatboundaries;

import java.math.BigDecimal;
import java.util.Objects;

public record Charge(String orderId, BigDecimal amount) {
    public Charge {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(amount, "amount");
        if (orderId.isBlank()) {
            throw new IllegalArgumentException("orderId must not be blank");
        }
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive: " + amount);
        }
    }
}
