package lld.m05.bridgeandindependentvariation;

import java.util.Objects;

public record Message(String recipient, String subject, String body) {
    public Message {
        Objects.requireNonNull(recipient, "recipient");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(body, "body");
        if (recipient.isBlank()) {
            throw new IllegalArgumentException("recipient must not be blank");
        }
    }
}
