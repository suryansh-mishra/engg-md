package lld.m05.adapterandfacadeatboundaries;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.Objects;

/** Object adapter: translates units, naming limits, result codes and exceptions in one place. */
public final class LegacyGatewayAdapter implements PaymentPort {
    static final int MAX_REF = 12;
    private final LegacyGateway gateway;

    public LegacyGatewayAdapter(LegacyGateway gateway) {
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    @Override
    public Outcome charge(Charge charge) {
        String ref = charge.orderId().toUpperCase(Locale.ROOT);
        if (ref.length() > MAX_REF) {
            throw new IllegalArgumentException("order id longer than " + MAX_REF + " characters: " + charge.orderId());
        }
        long cents = toCents(charge.amount());
        String reply;
        try {
            reply = gateway.submit(ref, cents);
        } catch (LegacyGateway.LegacyTimeoutException e) {
            return new Outcome.Unavailable("gateway timeout: " + e.getMessage());
        }
        return translate(reply);
    }

    static long toCents(BigDecimal amount) {
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("amount has sub-cent precision or is too large: " + amount, e);
        }
    }

    static Outcome translate(String reply) {
        if (reply == null) {
            return new Outcome.Unavailable("empty reply");
        }
        int colon = reply.indexOf(':');
        if (colon != 2) {
            return new Outcome.Unavailable("unrecognised reply: " + reply);
        }
        String code = reply.substring(0, 2);
        String detail = reply.substring(3);
        return switch (code) {
            case "00" -> new Outcome.Approved(detail);
            case "05", "51" -> new Outcome.Declined(detail);
            default -> new Outcome.Unavailable("unknown code " + code + ": " + detail);
        };
    }
}
