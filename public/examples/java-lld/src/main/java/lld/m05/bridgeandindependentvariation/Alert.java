package lld.m05.bridgeandindependentvariation;

import java.util.Objects;

public final class Alert extends Notification {
    private final String system;
    private final String detail;

    public Alert(Channel channel, String system, String detail) {
        super(channel);
        this.system = Objects.requireNonNull(system, "system");
        this.detail = Objects.requireNonNull(detail, "detail");
    }

    @Override
    protected String subject() {
        return "ALERT " + system;
    }

    @Override
    protected String body() {
        return detail;
    }
}
