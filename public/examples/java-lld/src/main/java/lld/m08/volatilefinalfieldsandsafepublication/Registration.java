package lld.m08.volatilefinalfieldsandsafepublication;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * The corrected form of the escaping constructor: the object is fully built, then published by a
 * static factory.
 *
 * <p>All fields are final and the reference is not shared before the constructor returns, so a
 * thread that obtains the reference by any route sees at least the values assigned in the
 * constructor (JLS 17.5). Objects that the final fields point to are covered only for the writes
 * made before the constructor finished.
 *
 * <p>Thread safety: immutable.
 */
public final class Registration {
    private final String name;
    private final int port;

    private Registration(String name, int port) {
        this.name = Objects.requireNonNull(name, "name");
        this.port = port;
    }

    public static Registration create(String name, int port, Consumer<Registration> listener) {
        Registration registration = new Registration(name, port);
        listener.accept(registration);
        return registration;
    }

    public String name() {
        return name;
    }

    public int port() {
        return port;
    }
}
