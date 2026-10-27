package lld.m02.recordsenumsandsealedtypes;

import java.util.List;

/**
 * A record whose component is a mutable type. A record's accessors and constructor copy
 * nothing by themselves; the compact constructor makes the defensive copy.
 */
public record Batch(String name, List<String> accountIds) {

    public Batch {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        accountIds = List.copyOf(accountIds);
    }
}
