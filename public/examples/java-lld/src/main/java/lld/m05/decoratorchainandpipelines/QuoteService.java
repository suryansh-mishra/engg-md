package lld.m05.decoratorchainandpipelines;

import java.math.BigDecimal;

/** The component interface shared by the real object and every decorator. */
public interface QuoteService {
    /** Price for the SKU; never null. Unknown SKUs throw IllegalArgumentException and decorators let it pass. */
    BigDecimal quote(String sku);
}
