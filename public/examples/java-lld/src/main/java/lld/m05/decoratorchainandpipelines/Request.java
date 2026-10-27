package lld.m05.decoratorchainandpipelines;

import java.util.Objects;

public record Request(String user, String payload) {
    public Request {
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(payload, "payload");
    }
}
