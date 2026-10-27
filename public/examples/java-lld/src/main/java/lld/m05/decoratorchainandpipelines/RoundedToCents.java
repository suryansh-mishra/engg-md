package lld.m05.decoratorchainandpipelines;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** Decorator that rounds to cents. Only correct as the outermost layer; see the order test. */
public final class RoundedToCents implements QuoteService {
    private final QuoteService inner;

    public RoundedToCents(QuoteService inner) {
        this.inner = Objects.requireNonNull(inner, "inner");
    }

    @Override
    public BigDecimal quote(String sku) {
        return inner.quote(sku).setScale(2, RoundingMode.HALF_UP);
    }
}
