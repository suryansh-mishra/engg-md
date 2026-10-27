package lld.m08.volatilefinalfieldsandsafepublication.demo;

import java.util.function.Consumer;

/**
 * Broken on purpose: the constructor hands {@code this} to a listener before the fields are
 * assigned. JLS 17.5 only promises final-field visibility to code that obtains the reference
 * after the constructor finishes, and it states the reference must not escape during
 * construction.
 *
 * <p>Thread safety: NOT safe. Even on one thread the listener sees default values.
 */
public final class EscapingRegistration {
    private final String name;
    private final int port;

    public EscapingRegistration(Consumer<EscapingRegistration> listener) {
        listener.accept(this);
        this.name = "orders";
        this.port = 8080;
    }

    public String name() {
        return name;
    }

    public int port() {
        return port;
    }
}
