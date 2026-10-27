package lld.m05.commandvisitorandthepatternbudget;

/** Delete keeps the text it removed: the state a command needs in order to undo itself. */
public final class Delete implements EditCommand {
    private final int position;
    private final int length;
    private String removed;

    public Delete(int position, int length) {
        this.position = position;
        this.length = length;
    }

    @Override
    public void apply(TextBuffer buffer) {
        removed = buffer.delete(position, length);
    }

    @Override
    public void undo(TextBuffer buffer) {
        if (removed == null) {
            throw new IllegalStateException("undo before apply: " + describe());
        }
        if (position > buffer.length()) {
            throw new IllegalStateException("buffer changed since apply: " + describe());
        }
        buffer.insert(position, removed);
        removed = null;
    }

    @Override
    public String describe() {
        return "delete " + length + " at " + position;
    }
}
