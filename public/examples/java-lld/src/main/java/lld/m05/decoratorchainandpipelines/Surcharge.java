package lld.m05.decoratorchainandpipelines;

import java.math.BigDecimal;
import java.util.Objects;

/** Decorator that adds a flat fee after the wrapped quote. */
public final class Surcharge implements QuoteService {
    private final QuoteService inner;
    private final BigDecimal fee;

    public Surcharge(QuoteService inner, BigDecimal fee) {
        this.inner = Objects.requireNonNull(inner, "inner");
        this.fee = Objects.requireNonNull(fee, "fee");
    }

    @Override
    public BigDecimal quote(String sku) {
        return inner.quote(sku).add(fee);
    }
}
