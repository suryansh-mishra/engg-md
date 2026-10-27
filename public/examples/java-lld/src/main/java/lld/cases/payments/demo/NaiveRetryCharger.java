package lld.cases.payments.demo;

import java.util.concurrent.atomic.AtomicLong;
import lld.cases.payments.Money;
import lld.cases.payments.OperationKind;
import lld.cases.payments.PaymentGateway;

/**
 * DELIBERATELY BROKEN teaching demo: on an unknown outcome it retries with a fresh token, so a gateway that applied
 * the first attempt and lost the response charges again. Bounded to three attempts. Never use outside the lesson.
 */
public final class NaiveRetryCharger {
    private final PaymentGateway gateway;
    private final AtomicLong tokens = new AtomicLong();

    public NaiveRetryCharger(PaymentGateway gateway) {
        this.gateway = gateway;
    }

    public PaymentGateway.Outcome charge(Money amount) {
        PaymentGateway.Outcome outcome = new PaymentGateway.Unknown("not sent");
        for (int attempt = 0; attempt < 3 && outcome instanceof PaymentGateway.Unknown; attempt++) {
            String freshToken = "naive-" + tokens.incrementAndGet();
            outcome = gateway.submit(new PaymentGateway.GatewayRequest(freshToken, OperationKind.AUTHORIZE, null, amount));
        }
        return outcome;
    }
}
