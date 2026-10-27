package lld.m05.adapterandfacadeatboundaries;

public sealed interface CheckoutResult {
    record Placed(String paymentReference, String shipmentId) implements CheckoutResult {}

    record OutOfStock(String sku) implements CheckoutResult {}

    record PaymentDeclined(String reason) implements CheckoutResult {}

    /** The charge may or may not have happened; stock stays reserved until someone reconciles. */
    record PaymentUnknown(String detail) implements CheckoutResult {}
}
