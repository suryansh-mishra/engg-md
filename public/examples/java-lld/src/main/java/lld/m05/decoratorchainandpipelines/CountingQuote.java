package lld.m05.decoratorchainandpipelines;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/** Decorator that counts calls, to show what a layer in the middle of a stack sees. */
public final class CountingQuote implements QuoteService {
    private final QuoteService inner;
    private final AtomicInteger calls = new AtomicInteger();

    public CountingQuote(QuoteService inner) {
        this.inner = Objects.requireNonNull(inner, "inner");
    }

    @Override
    public BigDecimal quote(String sku) {
        calls.incrementAndGet();
        return inner.quote(sku);
    }

    public int calls() {
        return calls.get();
    }
}
