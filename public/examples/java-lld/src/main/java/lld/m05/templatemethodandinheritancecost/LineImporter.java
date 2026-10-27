package lld.m05.templatemethodandinheritancecost;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Template method: {@link #importAll} fixes the algorithm (skip blanks, parse, filter, accept) and the
 * subclass supplies {@link #parse} and may override the two hooks. Failures raised by a hook are not caught:
 * only a malformed line, reported by {@code parse} as IllegalArgumentException, becomes a rejection.
 * Instances hold no state between calls, so a subclass without mutable fields may be shared by threads.
 */
public abstract class LineImporter {
    public record Entry(String key, int amount) {
        public Entry {
            Objects.requireNonNull(key, "key");
        }
    }

    public record Report(List<Entry> accepted, List<String> rejected) {
        public Report {
            accepted = List.copyOf(accepted);
            rejected = List.copyOf(rejected);
        }
    }

    public final Report importAll(List<String> lines) {
        List<Entry> accepted = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        int lineNumber = 0;
        for (String line : lines) {
            lineNumber++;
            if (line.isBlank()) {
                continue;
            }
            Entry entry;
            try {
                entry = parse(line);
            } catch (IllegalArgumentException e) {
                rejected.add("line " + lineNumber + ": " + e.getMessage());
                continue;
            }
            if (!accept(entry)) {
                rejected.add("line " + lineNumber + ": filtered " + entry.key());
                continue;
            }
            accepted.add(entry);
            afterAccepted(entry);
        }
        return new Report(accepted, rejected);
    }

    /** The mandatory step. Throw IllegalArgumentException for a malformed line. */
    protected abstract Entry parse(String line);

    /** Optional hook with a default: keep everything. */
    protected boolean accept(Entry entry) {
        return true;
    }

    /** Optional hook with an empty default. Runs only for accepted entries. */
    protected void afterAccepted(Entry entry) {}
}
