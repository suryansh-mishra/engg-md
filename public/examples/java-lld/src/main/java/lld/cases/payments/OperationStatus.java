package lld.cases.payments;

/** IN_DOUBT means the gateway outcome is not known. The only safe follow-up is to retry the same idempotency key. */
public enum OperationStatus {
    IN_DOUBT,
    APPROVED,
    DECLINED
}
