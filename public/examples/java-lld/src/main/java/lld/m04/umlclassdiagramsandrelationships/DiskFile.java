package lld.m04.umlclassdiagramsandrelationships;

import java.util.Objects;

/**
 * Composite part: owned by exactly one {@link Folder}, created only by it (package-private
 * constructor), and unusable once that folder is disposed. Java has no destructor, so "the part is
 * deleted with the whole" is modelled as a state the part checks, not as memory reclamation.
 *
 * <p>Thread safety: not thread-safe.
 */
public final class DiskFile {

    private final Folder owner;
    private final String name;
    private String content = "";
    private boolean disposed;

    DiskFile(Folder owner, String name) {
        this.owner = owner;
        this.name = name;
    }

    public String name() {
        return name;
    }

    public Folder folder() {
        return owner;
    }

    public void write(String text) {
        requireAlive();
        this.content = Objects.requireNonNull(text, "text");
    }

    public String read() {
        requireAlive();
        return content;
    }

    public boolean isDisposed() {
        return disposed;
    }

    void dispose() {
        disposed = true;
        content = "";
    }

    private void requireAlive() {
        if (disposed) {
            throw new IllegalStateException("file '" + name + "' was disposed with its folder '" + owner.name() + "'");
        }
    }
}
