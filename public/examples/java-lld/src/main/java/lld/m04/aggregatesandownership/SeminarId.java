package lld.m04.aggregatesandownership;

import java.util.Objects;

/** Identity of a {@link Seminar}. Other aggregates hold this id, never the object. */
public record SeminarId(String value) {
    public SeminarId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("seminar id must not be blank");
        }
    }
}
