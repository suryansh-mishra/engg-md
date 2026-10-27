package lld.m04.umlclassdiagramsandrelationships;

import java.util.Objects;

/** Association target. Multiplicity from {@link Book}: every book has exactly one author. */
public record Author(String name) {
    public Author {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("author name must not be blank");
        }
    }
}
