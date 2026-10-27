package lld.m05.commandvisitorandthepatternbudget;

import java.util.Objects;

public final class Insert implements EditCommand {
    private final int position;
    private final String text;
    private boolean applied;

    public Insert(int position, String text) {
        this.position = position;
        this.text = Objects.requireNonNull(text, "text");
    }

    @Override
    public void apply(TextBuffer buffer) {
        buffer.insert(position, text);
        applied = true;
    }

    @Override
    public void undo(TextBuffer buffer) {
        if (!applied) {
            throw new IllegalStateException("undo before apply: " + describe());
        }
        if (position + text.length() > buffer.length() || !buffer.slice(position, text.length()).equals(text)) {
            throw new IllegalStateException("buffer changed since apply: " + describe());
        }
        buffer.delete(position, text.length());
        applied = false;
    }

    @Override
    public String describe() {
        return "insert '" + text + "' at " + position;
    }
}
