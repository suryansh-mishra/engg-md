package lld.m04.umlclassdiagramsandrelationships;

import java.util.Objects;

/**
 * Association Book (0..*) to Author (1), navigable from Book only. The author end has multiplicity
 * "exactly one", which the constructor enforces; the diagram's other end (an Author knowing its
 * books) is deliberately not navigable and has no field.
 */
public final class Book {

    private final String title;
    private final Author author;

    public Book(String title, Author author) {
        this.title = Objects.requireNonNull(title, "title");
        this.author = Objects.requireNonNull(author, "author");
    }

    public String title() {
        return title;
    }

    public Author author() {
        return author;
    }
}
