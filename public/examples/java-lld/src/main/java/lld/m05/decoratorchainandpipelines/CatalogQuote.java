package lld.m05.decoratorchainandpipelines;

import java.math.BigDecimal;
import java.util.Map;

public final class CatalogQuote implements QuoteService {
    private final Map<String, BigDecimal> prices;

    public CatalogQuote(Map<String, BigDecimal> prices) {
        this.prices = Map.copyOf(prices);
    }

    @Override
    public BigDecimal quote(String sku) {
        BigDecimal p = prices.get(sku);
        if (p == null) {
            throw new IllegalArgumentException("unknown sku " + sku);
        }
        return p;
    }
}
