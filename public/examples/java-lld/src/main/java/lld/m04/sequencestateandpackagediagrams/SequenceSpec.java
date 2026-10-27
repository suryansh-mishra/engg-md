package lld.m04.sequencestateandpackagediagrams;

import java.util.List;

/**
 * Tiny text form of a sequence diagram: one {@code Sender -> Receiver : message} per line. It
 * checks message order and endpoints only; it says nothing about timing, concurrency or what the
 * messages contain.
 */
public final class SequenceSpec {

    private SequenceSpec() {
    }

    public static List<String> parse(String diagram) {
        List<String> lines = diagram.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        for (String line : lines) {
            if (!line.matches("\\w+ -> \\w+ : \\w+")) {
                throw new IllegalArgumentException("not a message line: '" + line + "'");
            }
        }
        return lines;
    }
}
