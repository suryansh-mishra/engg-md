package lld.m04.sequencestateandpackagediagrams.sample.app;

import java.util.List;
import lld.m04.sequencestateandpackagediagrams.sample.domain.Price;

/** Application layer: orchestrates domain objects; depends on domain only. */
public final class Basket {

    public Price total(List<Price> prices) {
        Price sum = new Price(0);
        for (Price price : prices) {
            sum = sum.plus(price);
        }
        return sum;
    }
}
