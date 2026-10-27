package lld.m05.abstractfactoryandprototype;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Prototype registry. It stores a private copy at registration and hands out a fresh copy on every request,
 * so neither the registrant nor a client can change what later clients receive. Thread safe.
 */
public final class ChecklistRegistry {
    private final Map<String, Checklist> prototypes = new HashMap<>();

    public synchronized void register(String name, Checklist prototype) {
        Objects.requireNonNull(name, "name");
        prototypes.put(name, prototype.copy());
    }

    public synchronized Checklist create(String name) {
        Checklist prototype = prototypes.get(name);
        if (prototype == null) {
            throw new IllegalArgumentException("no prototype named " + name);
        }
        return prototype.copy();
    }
}
