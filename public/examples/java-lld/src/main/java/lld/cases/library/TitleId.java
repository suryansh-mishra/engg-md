package lld.cases.library;

/** Identity of a title: the abstract work a member wants, not a physical copy. */
public record TitleId(String value) {
    public TitleId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("title id must not be blank");
        }
    }
}
