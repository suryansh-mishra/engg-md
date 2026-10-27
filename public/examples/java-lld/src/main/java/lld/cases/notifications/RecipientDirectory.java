package lld.cases.notifications;

import java.util.Optional;

/** Port to wherever recipients and their preferences live. Called outside any dispatcher lock. */
@FunctionalInterface
public interface RecipientDirectory {
    Optional<Recipient> find(String recipientId);
}
