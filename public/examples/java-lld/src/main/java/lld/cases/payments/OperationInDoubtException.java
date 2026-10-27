package lld.cases.payments;

/** A new command was refused because an earlier operation on the payment has an unknown outcome. */
public final class OperationInDoubtException extends PaymentException {
    private final String blockingKey;

    public OperationInDoubtException(PaymentId id, String blockingKey) {
        super("payment " + id.value() + " has an operation in doubt (key " + blockingKey + "); retry that key or resolve");
        this.blockingKey = blockingKey;
    }

    public String blockingKey() {
        return blockingKey;
    }
}
