package lld.m05.decoratorchainandpipelines;

import java.math.BigDecimal;
import java.util.Objects;

/** Decorator: same interface in and out, adds percent-off behaviour, always delegates. */
public final class Discounted implements QuoteService {
    private final QuoteService inner;
    private final BigDecimal factor;

    public Discounted(QuoteService inner, int percentOff) {
        if (percentOff < 0 || percentOff > 100) {
            throw new IllegalArgumentException("percentOff must be 0..100");
        }
        this.inner = Objects.requireNonNull(inner, "inner");
        this.factor = BigDecimal.valueOf(100 - percentOff).movePointLeft(2);
    }

    @Override
    public BigDecimal quote(String sku) {
        return inner.quote(sku).multiply(factor);
    }
}
