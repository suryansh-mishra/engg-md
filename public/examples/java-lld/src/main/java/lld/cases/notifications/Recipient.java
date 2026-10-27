package lld.cases.notifications;

import java.util.Map;
import java.util.Set;

/** Who can be notified where. Immutable. A channel is used only if it is both enabled and has an address. */
public record Recipient(String id, Map<Channel, String> addresses, Set<Channel> enabled, Set<String> mutedCategories) {
    public Recipient {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("recipient id must be non-blank");
        }
        addresses = Map.copyOf(addresses);
        enabled = Set.copyOf(enabled);
        mutedCategories = Set.copyOf(mutedCategories);
    }
}
