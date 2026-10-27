package lld.m04.sequencestateandpackagediagrams.sample.infra;

import java.util.List;
import lld.m04.sequencestateandpackagediagrams.sample.app.Basket;
import lld.m04.sequencestateandpackagediagrams.sample.domain.Price;

/** Edge layer: may depend on app and domain; nothing may depend on it. */
public final class TextReceipt {

    public String render(List<Price> prices) {
        return "TOTAL " + new Basket().total(prices).cents();
    }
}
