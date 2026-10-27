package lld.m05.compositeanditeratorcontracts;

/** Leaf: has a size and no children, and offers no way to add any. */
public final class FileEntry extends Entry {
    private final long size;

    public FileEntry(String name, long size) {
        super(name);
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative: " + size);
        }
        this.size = size;
    }

    @Override
    public long size() {
        return size;
    }

    @Override
    int height() {
        return 0;
    }
}
