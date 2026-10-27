package lld.m05.adapterandfacadeatboundaries.demo;

import lld.m05.adapterandfacadeatboundaries.Charge;
import lld.m05.adapterandfacadeatboundaries.LegacyGateway;
import lld.m05.adapterandfacadeatboundaries.Outcome;
import lld.m05.adapterandfacadeatboundaries.PaymentPort;

/** Anti-example: converts with double and ignores the legacy length limit. Do not copy. */
public final class FloatingAdapter implements PaymentPort {
    private final LegacyGateway gateway;

    public FloatingAdapter(LegacyGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public Outcome charge(Charge charge) {
        long cents = (long) (charge.amount().doubleValue() * 100);
        try {
            String reply = gateway.submit(charge.orderId(), cents);
            return reply.startsWith("00") ? new Outcome.Approved(reply) : new Outcome.Declined(reply);
        } catch (LegacyGateway.LegacyTimeoutException e) {
            return new Outcome.Declined("timeout");
        }
    }
}
