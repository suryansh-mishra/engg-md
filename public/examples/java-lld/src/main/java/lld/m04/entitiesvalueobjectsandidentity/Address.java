package lld.m04.entitiesvalueobjectsandidentity;

import java.util.Locale;
import java.util.Objects;

/**
 * Value object: no identity, equal when every component is equal. Components are normalized
 * in the constructor so that "same address" is decided once, here.
 */
public record Address(String street, String city, String postcode) {

    public Address {
        street = requireText(street, "street");
        city = requireText(city, "city");
        postcode = requireText(postcode, "postcode").toUpperCase(Locale.ROOT).replace(" ", "");
    }

    private static String requireText(String text, String name) {
        Objects.requireNonNull(text, name);
        String stripped = text.strip();
        if (stripped.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return stripped;
    }
}
