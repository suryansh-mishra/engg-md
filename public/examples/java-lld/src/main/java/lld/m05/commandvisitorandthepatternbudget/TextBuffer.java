package lld.m05.commandvisitorandthepatternbudget;

import java.util.Objects;

/** The receiver: a mutable text buffer. Commands call it; the buffer knows nothing about undo. */
public final class TextBuffer {
    private final StringBuilder text = new StringBuilder();

    public void insert(int position, String s) {
        Objects.requireNonNull(s, "s");
        checkPosition(position, text.length());
        text.insert(position, s);
    }

    /** Removes and returns the deleted text so a caller can restore it. */
    public String delete(int position, int length) {
        if (length < 0) {
            throw new IllegalArgumentException("length must not be negative");
        }
        checkPosition(position, text.length());
        if (position + length > text.length()) {
            throw new IndexOutOfBoundsException("range " + position + ".." + (position + length) + " exceeds " + text.length());
        }
        String removed = text.substring(position, position + length);
        text.delete(position, position + length);
        return removed;
    }

    public String slice(int position, int length) {
        checkPosition(position, text.length());
        if (length < 0 || position + length > text.length()) {
            throw new IndexOutOfBoundsException("range exceeds buffer");
        }
        return text.substring(position, position + length);
    }

    public int length() {
        return text.length();
    }

    public String text() {
        return text.toString();
    }

    private static void checkPosition(int position, int length) {
        if (position < 0 || position > length) {
            throw new IndexOutOfBoundsException("position " + position + " outside 0.." + length);
        }
    }
}
