package lld.m11.crashrecoveryandpartialfailureinlld;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** An at-least-once bus: the same event id can be appended more than once; consumers must dedupe by id. */
public final class EventBus {

    private final List<String> published = new ArrayList<>();

    public synchronized void publish(String eventId) {
        published.add(Objects.requireNonNull(eventId, "eventId"));
    }

    public synchronized List<String> published() {
        return List.copyOf(published);
    }
}
