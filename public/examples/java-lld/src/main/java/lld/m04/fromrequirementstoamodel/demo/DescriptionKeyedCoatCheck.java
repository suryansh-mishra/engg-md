package lld.m04.fromrequirementstoamodel.demo;

import java.util.HashMap;
import java.util.Map;

/**
 * Deliberately wrong model: it treats the coat's description as the coat's identity.
 * Kept in a demo package to show the failure; do not copy it.
 */
public final class DescriptionKeyedCoatCheck {

    private final Map<String, String> ownerByDescription = new HashMap<>();

    public void checkIn(String description, String guest) {
        ownerByDescription.put(description, guest);
    }

    public int coatsOnHooks() {
        return ownerByDescription.size();
    }

    public String ownerOf(String description) {
        return ownerByDescription.get(description);
    }
}
