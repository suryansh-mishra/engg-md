package lld.m05.mementoflyweightinterpreterandpatterncoverage.demo;

import java.util.ArrayList;
import java.util.List;

/** Anti-example: the memento keeps a reference to the live list instead of a copy, so it changes with the editor. */
public final class AliasingEditor {
    public record Memento(List<String> lines) {}

    private List<String> lines = new ArrayList<>();

    public void append(String line) {
        lines.add(line);
    }

    public Memento save() {
        return new Memento(lines);
    }

    public void restore(Memento memento) {
        lines = memento.lines();
    }

    public List<String> lines() {
        return List.copyOf(lines);
    }
}
