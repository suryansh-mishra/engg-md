package lld.m05.observerandeventlisteners;

import java.util.List;

/** What one publish call did: how many listeners ran without failing, and who failed. Nothing is swallowed. */
public record Delivery<E>(int delivered, List<ListenerFailure<E>> failures) {
    public Delivery {
        failures = List.copyOf(failures);
    }

    public boolean allSucceeded() {
        return failures.isEmpty();
    }
}
