package lld.m05.cohesioncouplingandsrp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;

/**
 * Reason to change: the tax rule. Pure computation with no I/O and no mutable state.
 *
 * <p>Thread safety: immutable, so safe to share.
 */
public final class TaxCalculator {
    private final BigDecimal ratePercent;

    public TaxCalculator(BigDecimal ratePercent) {
        Objects.requireNonNull(ratePercent, "ratePercent");
        if (ratePercent.signum() < 0) {
            throw new IllegalArgumentException("rate must not be negative");
        }
        this.ratePercent = ratePercent;
    }

    public BigDecimal subtotal(List<LineItem> lines) {
        BigDecimal sum = BigDecimal.ZERO;
        for (LineItem line : lines) {
            sum = sum.add(line.total());
        }
        return sum;
    }

    public BigDecimal tax(List<LineItem> lines) {
        return subtotal(lines).multiply(ratePercent).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
    }
}
