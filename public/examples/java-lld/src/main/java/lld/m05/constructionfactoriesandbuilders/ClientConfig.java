package lld.m05.constructionfactoriesandbuilders;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable client configuration. Two required fields, several optional ones, rules across fields checked once at build(). */
public final class ClientConfig {
    private final Endpoint endpoint;
    private final Duration connectTimeout;
    private final Duration readTimeout;
    private final int maxRetries;
    private final boolean tls;
    private final Map<String, String> headers;

    private ClientConfig(Builder b) {
        this.endpoint = b.endpoint;
        this.connectTimeout = b.connectTimeout;
        this.readTimeout = b.readTimeout;
        this.maxRetries = b.maxRetries;
        this.tls = b.tls;
        this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(b.headers));
    }

    public static Builder builder(Endpoint endpoint) {
        return new Builder(endpoint);
    }

    /** A preset is just a static factory over the builder. */
    public static ClientConfig defaults(Endpoint endpoint) {
        return builder(endpoint).build();
    }

    public Endpoint endpoint() {
        return endpoint;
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

    public Map<String, String> headers() {
        return headers;
    }

    /** Starts a new builder from this value; the original is untouched. */
    public Builder toBuilder() {
        Builder b = new Builder(endpoint)
                .connectTimeout(connectTimeout)
                .readTimeout(readTimeout)
                .maxRetries(maxRetries)
                .tls(tls);
        headers.forEach(b::header);
        return b;
    }

    public static final class Builder {
        private final Endpoint endpoint;
        private Duration connectTimeout = Duration.ofSeconds(5);
        private Duration readTimeout = Duration.ofSeconds(30);
        private int maxRetries = 2;
        private boolean tls = true;
        private final Map<String, String> headers = new LinkedHashMap<>();

        private Builder(Endpoint endpoint) {
            this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        }

        public Builder connectTimeout(Duration d) {
            this.connectTimeout = Objects.requireNonNull(d, "connectTimeout");
            return this;
        }

        public Builder readTimeout(Duration d) {
            this.readTimeout = Objects.requireNonNull(d, "readTimeout");
            return this;
        }

        public Builder maxRetries(int n) {
            this.maxRetries = n;
            return this;
        }

        public Builder tls(boolean on) {
            this.tls = on;
            return this;
        }

        public Builder header(String name, String value) {
            headers.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
            return this;
        }

        /** Checks every rule and reports all violations together, so a caller fixes them in one pass. */
        public ClientConfig build() {
            List<String> problems = new ArrayList<>();
            if (connectTimeout.isNegative() || connectTimeout.isZero()) {
                problems.add("connectTimeout must be positive");
            }
            if (readTimeout.compareTo(connectTimeout) < 0) {
                problems.add("readTimeout must be at least connectTimeout");
            }
            if (maxRetries < 0 || maxRetries > 10) {
                problems.add("maxRetries must be in 0..10 but was " + maxRetries);
            }
            if (!tls && endpoint.port() == 443) {
                problems.add("port 443 requires tls");
            }
            if (!problems.isEmpty()) {
                throw new IllegalStateException("invalid ClientConfig: " + String.join("; ", problems));
            }
            return new ClientConfig(this);
        }
    }
}
