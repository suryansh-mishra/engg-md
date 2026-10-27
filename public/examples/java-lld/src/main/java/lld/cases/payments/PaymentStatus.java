package lld.cases.payments;

/**
 * NEW -> AUTHORIZED | DECLINED; AUTHORIZED -> CAPTURED; CAPTURED -> REFUNDED once the full captured amount has been
 * refunded (partial refunds keep CAPTURED). NEW stays NEW while the authorize call is in doubt.
 */
public enum PaymentStatus {
    NEW,
    AUTHORIZED,
    CAPTURED,
    REFUNDED,
    DECLINED
}
