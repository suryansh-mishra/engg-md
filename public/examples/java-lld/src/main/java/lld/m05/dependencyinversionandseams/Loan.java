package lld.m05.dependencyinversionandseams;

import java.time.Instant;
import java.util.Objects;

/** A book on loan. Immutable. */
public record Loan(String bookId, String member, Instant dueAt) {
    public Loan {
        Objects.requireNonNull(bookId, "bookId");
        Objects.requireNonNull(member, "member");
        Objects.requireNonNull(dueAt, "dueAt");
        if (bookId.isBlank() || member.isBlank()) {
            throw new IllegalArgumentException("bookId and member must be non-blank");
        }
    }
}
