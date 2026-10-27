package lld.m02.identityequalityandhashcode;

import java.util.Locale;
import java.util.Objects;

/**
 * A correct value class: equality is by {@code code}, normalized to upper case, and
 * {@code equals} and {@code hashCode} use the same field. Immutable; safe to share.
 */
public final class Sku {

    private final String code;

    public Sku(String code) {
        Objects.requireNonNull(code, "code");
        String normalized = code.strip().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("sku code must not be blank");
        }
        this.code = normalized;
    }

    public String code() {
        return code;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Sku that)) {
            return false;
        }
        return code.equals(that.code);
    }

    @Override
    public int hashCode() {
        return code.hashCode();
    }

    @Override
    public String toString() {
        return "Sku[" + code + "]";
    }
}
