package lld.cases.payments;

/**
 * Port to an external processor. Contract the service relies on: {@code submit} is idempotent per
 * {@link GatewayRequest#token()} (a repeated token never produces a second effect), and {@code lookup} reports what the
 * processor knows about a token. Implementations may throw {@link RuntimeException} on transport failure; the service
 * treats that as an unknown outcome, never as a decline.
 */
public interface PaymentGateway {
    Outcome submit(GatewayRequest request);

    Lookup lookup(String token);

    record GatewayRequest(String token, OperationKind kind, String authorizationRef, Money amount) { }

    sealed interface Outcome permits Approved, Declined, Unknown { }

    record Approved(String providerRef) implements Outcome { }

    record Declined(String reason) implements Outcome { }

    record Unknown(String detail) implements Outcome { }

    sealed interface Lookup permits Found, NeverReceived, StillUnknown { }

    /** The processor knows the token and its outcome is definite (approved or declined). */
    record Found(Outcome outcome) implements Lookup {
        public Found {
            if (outcome instanceof Unknown) {
                throw new IllegalArgumentException("a found outcome must be definite");
            }
        }
    }

    /** The processor has positively never seen the token, so resubmitting the same token is safe. */
    record NeverReceived() implements Lookup { }

    record StillUnknown(String detail) implements Lookup { }
}
