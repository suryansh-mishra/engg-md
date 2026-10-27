package lld.m05.constructionfactoriesandbuilders;

import java.util.Locale;
import java.util.Objects;

/** Immutable host and port. Construction goes through named static factories, not a public constructor. */
public final class Endpoint {
    private final String host;
    private final int port;

    private Endpoint(String host, int port) {
        this.host = host;
        this.port = port;
    }

    /** Static factory with validation and normalisation; it has a name that says what it takes. */
    public static Endpoint of(String host, int port) {
        Objects.requireNonNull(host, "host");
        String normalised = host.strip().toLowerCase(Locale.ROOT);
        if (normalised.isEmpty()) {
            throw new IllegalArgumentException("host must not be blank");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        return new Endpoint(normalised, port);
    }

    /** Second static factory: same type, different meaning of the input. */
    public static Endpoint https(String host) {
        return of(host, 443);
    }

    /** Parses host:port. A static factory may refuse input; a constructor cannot return a failure value. */
    public static Endpoint parse(String hostAndPort) {
        Objects.requireNonNull(hostAndPort, "hostAndPort");
        int colon = hostAndPort.lastIndexOf(':');
        if (colon < 0) {
            throw new IllegalArgumentException("expected host:port but got '" + hostAndPort + "'");
        }
        try {
            return of(hostAndPort.substring(0, colon), Integer.parseInt(hostAndPort.substring(colon + 1).strip()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("port is not a number in '" + hostAndPort + "'", e);
        }
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Endpoint e && e.port == port && e.host.equals(host);
    }

    @Override
    public int hashCode() {
        return Objects.hash(host, port);
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
