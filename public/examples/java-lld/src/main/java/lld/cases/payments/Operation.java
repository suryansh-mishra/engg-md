package lld.cases.payments;

/** Immutable view of one gateway operation. {@code token} is the stable identifier sent to the gateway on every try. */
public record Operation(String key, OperationKind kind, Money amount, String token, OperationStatus status,
        String providerRef, String detail) { }
