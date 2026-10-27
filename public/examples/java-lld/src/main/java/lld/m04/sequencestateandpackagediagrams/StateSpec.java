package lld.m04.sequencestateandpackagediagrams;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Text form of a state diagram: one {@code FROM -EVENT-> TO} edge per line. Used to check that the
 * drawn edges and the implemented transition function are the same set.
 */
public final class StateSpec {

    private StateSpec() {
    }

    public static Set<String> parse(String diagram) {
        Set<String> edges = new LinkedHashSet<>();
        for (String raw : diagram.lines().toList()) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (!line.matches("[A-Z_]+ -[A-Z_]+-> [A-Z_]+")) {
                throw new IllegalArgumentException("not an edge: '" + line + "'");
            }
            if (!edges.add(line)) {
                throw new IllegalArgumentException("duplicate edge: '" + line + "'");
            }
        }
        return edges;
    }

    /** All edges the turnstile implements, in the same text form. */
    public static Set<String> implemented() {
        Set<String> edges = new LinkedHashSet<>();
        for (Turnstile.State from : Turnstile.State.values()) {
            for (Turnstile.Event event : Turnstile.Event.values()) {
                Turnstile.next(from, event).ifPresent(to -> edges.add(from + " -" + event + "-> " + to));
            }
        }
        return edges;
    }
}
