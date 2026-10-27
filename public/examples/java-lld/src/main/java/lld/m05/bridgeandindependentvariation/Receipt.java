package lld.m05.bridgeandindependentvariation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

public final class Receipt extends Notification {
    private final String orderId;
    private final BigDecimal total;

    public Receipt(Channel channel, String orderId, BigDecimal total) {
        super(channel);
        this.orderId = Objects.requireNonNull(orderId, "orderId");
        this.total = Objects.requireNonNull(total, "total").setScale(2, RoundingMode.UNNECESSARY);
    }

    @Override
    protected String subject() {
        return "Receipt " + orderId;
    }

    @Override
    protected String body() {
        return "Total paid: " + total.toPlainString();
    }
}
