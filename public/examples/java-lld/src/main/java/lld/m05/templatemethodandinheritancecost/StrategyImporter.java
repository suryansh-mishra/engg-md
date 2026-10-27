package lld.m05.templatemethodandinheritancecost;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The same algorithm as {@link LineImporter} with the varying steps passed in as functions. The class is
 * final, so there is nothing to override and no hook can call back into half-built subclass state.
 */
public final class StrategyImporter {
    private final Function<String, LineImporter.Entry> parser;
    private final Predicate<LineImporter.Entry> filter;
    private final Consumer<LineImporter.Entry> onAccepted;

    public StrategyImporter(
            Function<String, LineImporter.Entry> parser,
            Predicate<LineImporter.Entry> filter,
            Consumer<LineImporter.Entry> onAccepted) {
        this.parser = Objects.requireNonNull(parser, "parser");
        this.filter = Objects.requireNonNull(filter, "filter");
        this.onAccepted = Objects.requireNonNull(onAccepted, "onAccepted");
    }

    public LineImporter.Report importAll(List<String> lines) {
        List<LineImporter.Entry> accepted = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        int lineNumber = 0;
        for (String line : lines) {
            lineNumber++;
            if (line.isBlank()) {
                continue;
            }
            LineImporter.Entry entry;
            try {
                entry = parser.apply(line);
            } catch (IllegalArgumentException e) {
                rejected.add("line " + lineNumber + ": " + e.getMessage());
                continue;
            }
            if (!filter.test(entry)) {
                rejected.add("line " + lineNumber + ": filtered " + entry.key());
                continue;
            }
            accepted.add(entry);
            onAccepted.accept(entry);
        }
        return new LineImporter.Report(accepted, rejected);
    }
}
