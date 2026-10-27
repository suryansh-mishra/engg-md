package lld.m05.stateandmediator;

import java.util.Optional;

/** A rule the mediator consults before delivery. Keeping rules here stops the room class growing a branch per rule. */
@FunctionalInterface
public interface MessagePolicy {
    /** Returns a reason to refuse the message, or empty to allow it. */
    Optional<String> veto(String sender, String text);
}
