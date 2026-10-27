package lld.m02.identityequalityandhashcode;

/**
 * BROKEN ON PURPOSE: {@code equals} and {@code hashCode} are consistent with each other, but
 * both depend on a field that can change. A mutable field in a hash-based key lets the key
 * "move" after insertion. Not thread-safe.
 */
public final class MutableKey {

    private String label;

    public MutableKey(String label) {
        this.label = label;
    }

    public void rename(String newLabel) {
        this.label = newLabel;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof MutableKey that && label.equals(that.label);
    }

    @Override
    public int hashCode() {
        return label.hashCode();
    }
}
