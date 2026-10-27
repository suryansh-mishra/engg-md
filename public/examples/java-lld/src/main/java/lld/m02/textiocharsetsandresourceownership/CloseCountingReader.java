package lld.m02.textiocharsetsandresourceownership;

import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;

/** Test helper that counts how many times {@code close()} was called. Not thread-safe. */
public final class CloseCountingReader extends FilterReader {

    private int closeCalls;

    public CloseCountingReader(Reader in) {
        super(in);
    }

    @Override
    public void close() throws IOException {
        closeCalls++;
        super.close();
    }

    public int closeCalls() {
        return closeCalls;
    }
}
