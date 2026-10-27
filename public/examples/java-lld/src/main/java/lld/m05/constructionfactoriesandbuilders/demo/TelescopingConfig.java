package lld.m05.constructionfactoriesandbuilders.demo;

import java.time.Duration;

/** Failure demo: positional constructor where two adjacent parameters have the same type. */
public final class TelescopingConfig {
    private final String host;
    private final Duration connectTimeout;
    private final Duration readTimeout;
    private final int maxRetries;
    private final boolean tls;

    public TelescopingConfig(String host, Duration connectTimeout, Duration readTimeout, int maxRetries, boolean tls) {
        this.host = host;
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
        this.maxRetries = maxRetries;
        this.tls = tls;
    }

    public String host() {
        return host;
    }

    public Duration connectTimeout() {
        return connectTimeout;
    }

    public Duration readTimeout() {
        return readTimeout;
    }

    public int maxRetries() {
        return maxRetries;
    }

    public boolean tls() {
        return tls;
    }
}
