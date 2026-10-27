package lld.m04.sequencestateandpackagediagrams;

import java.util.Optional;

/**
 * A two-state turnstile. {@link #next} is the complete transition function; a state diagram
 * should list exactly these edges.
 *
 * <p>Thread safety: immutable enums and a pure function.
 */
public final class Turnstile {

    public enum State { LOCKED, UNLOCKED }

    public enum Event { COIN, PUSH }

    private Turnstile() {
    }

    /** The next state, or empty when the event has no effect in that state and is not drawn. */
    public static Optional<State> next(State from, Event event) {
        return switch (from) {
            case LOCKED -> event == Event.COIN ? Optional.of(State.UNLOCKED) : Optional.empty();
            case UNLOCKED -> event == Event.PUSH ? Optional.of(State.LOCKED) : Optional.empty();
        };
    }
}
