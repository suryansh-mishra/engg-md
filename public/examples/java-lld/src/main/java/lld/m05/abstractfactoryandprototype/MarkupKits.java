package lld.m05.abstractfactoryandprototype;

import java.util.Locale;
import java.util.Objects;

/** A static factory that picks a kit by name. It is a named static method, not the Factory Method pattern. */
public final class MarkupKits {
    private MarkupKits() {}

    public static MarkupKit named(String family) {
        Objects.requireNonNull(family, "family");
        return switch (family.toLowerCase(Locale.ROOT)) {
            case "html" -> new HtmlKit();
            case "markdown" -> new MarkdownKit();
            default -> throw new IllegalArgumentException("unknown markup family: " + family);
        };
    }
}
