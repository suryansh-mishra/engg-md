package lld.m05.liskovispandbehavioralcontracts;

import java.util.Objects;

/** A client that needs only the read role, so it accepts any Lookup, mutable or frozen. */
public final class NameDirectory {
    private final Lookup<String, String> names;

    public NameDirectory(Lookup<String, String> names) {
        this.names = Objects.requireNonNull(names, "names");
    }

    public String describe(String id) {
        return names.find(id).map(name -> id + " is " + name).orElse(id + " is unknown");
    }
}
