package lld.m04.umlclassdiagramsandrelationships;

import java.math.BigDecimal;

/** Generalization: a savings account IS an account and adds an interest operation without weakening any rule. */
public final class SavingsAccount extends Account {

    private final BigDecimal ratePercent;

    public SavingsAccount(BigDecimal ratePercent) {
        if (ratePercent.signum() < 0) {
            throw new IllegalArgumentException("rate must not be negative");
        }
        this.ratePercent = ratePercent;
    }

    public void addInterest() {
        BigDecimal interest = balance().multiply(ratePercent).movePointLeft(2);
        if (interest.signum() > 0) {
            deposit(interest);
        }
    }
}
