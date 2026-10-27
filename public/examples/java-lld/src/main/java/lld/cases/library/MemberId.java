package lld.cases.library;

/** Identity of a member. Members are referenced by identity, never by object. */
public record MemberId(String value) {
    public MemberId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("member id must not be blank");
        }
    }
}
