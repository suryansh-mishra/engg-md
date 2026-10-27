package lld.m05.commandvisitorandthepatternbudget;

/**
 * A request turned into an object. {@code undo} must be called only after {@code apply} succeeded and only when the
 * buffer is in the state {@code apply} left it in; implementations check this and throw IllegalStateException.
 */
public interface EditCommand {
    void apply(TextBuffer buffer);

    void undo(TextBuffer buffer);

    String describe();
}
