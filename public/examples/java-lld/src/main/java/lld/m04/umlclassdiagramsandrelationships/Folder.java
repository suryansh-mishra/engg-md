package lld.m04.umlclassdiagramsandrelationships;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Composite aggregation: Folder (whole, filled diamond) owns 0..* {@link DiskFile}; each file has
 * exactly one folder. Files are created through {@link #createFile}, so no file can be attached to
 * a second owner, and {@link #dispose()} ends every part's life together.
 *
 * <p>Thread safety: not thread-safe.
 */
public final class Folder {

    private final String name;
    private final Map<String, DiskFile> files = new LinkedHashMap<>();
    private boolean disposed;

    public Folder(String name) {
        this.name = Objects.requireNonNull(name, "name");
    }

    public String name() {
        return name;
    }

    public DiskFile createFile(String fileName) {
        if (disposed) {
            throw new IllegalStateException("folder '" + name + "' is disposed");
        }
        Objects.requireNonNull(fileName, "fileName");
        if (files.containsKey(fileName)) {
            throw new IllegalArgumentException("duplicate file name: " + fileName);
        }
        DiskFile file = new DiskFile(this, fileName);
        files.put(fileName, file);
        return file;
    }

    public Collection<DiskFile> files() {
        return Collections.unmodifiableCollection(files.values());
    }

    public void dispose() {
        for (DiskFile file : new ArrayList<>(files.values())) {
            file.dispose();
        }
        files.clear();
        disposed = true;
    }
}
