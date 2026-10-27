package lld.cases.notifications;

/** Per-channel result. PROVIDER_ACCEPTED is the strongest claim this module can make; it is not "delivered". */
public enum ChannelStatus {
    PENDING, PROVIDER_ACCEPTED, FAILED, SKIPPED;

    public boolean isTerminal() {
        return this != PENDING;
    }
}
