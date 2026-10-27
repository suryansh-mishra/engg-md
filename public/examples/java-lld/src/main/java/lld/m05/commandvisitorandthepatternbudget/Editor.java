package lld.m05.commandvisitorandthepatternbudget;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/** The invoker. History is bounded, so a long session cannot grow memory without limit. */
public final class Editor {
    private final TextBuffer buffer = new TextBuffer();
    private final Deque<EditCommand> undoStack = new ArrayDeque<>();
    private final Deque<EditCommand> redoStack = new ArrayDeque<>();
    private final int maxHistory;

    public Editor(int maxHistory) {
        if (maxHistory < 1) {
            throw new IllegalArgumentException("maxHistory must be at least 1");
        }
        this.maxHistory = maxHistory;
    }

    /** Runs the command. If it throws, history is untouched. A successful new command clears redo. */
    public void execute(EditCommand command) {
        Objects.requireNonNull(command, "command");
        command.apply(buffer);
        undoStack.push(command);
        if (undoStack.size() > maxHistory) {
            undoStack.removeLast();
        }
        redoStack.clear();
    }

    public boolean undo() {
        EditCommand c = undoStack.peek();
        if (c == null) {
            return false;
        }
        c.undo(buffer);
        undoStack.pop();
        redoStack.push(c);
        return true;
    }

    public boolean redo() {
        EditCommand c = redoStack.peek();
        if (c == null) {
            return false;
        }
        c.apply(buffer);
        redoStack.pop();
        undoStack.push(c);
        return true;
    }

    public String text() {
        return buffer.text();
    }

    public List<String> undoHistory() {
        return undoStack.stream().map(EditCommand::describe).toList();
    }

    public int redoDepth() {
        return redoStack.size();
    }
}
