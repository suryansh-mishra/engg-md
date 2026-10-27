package lld.m04.aggregatesandownership;

import java.util.Objects;

/** Identity of a {@link Student}. */
public record StudentId(String value) {
    public StudentId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("student id must not be blank");
        }
    }
}
