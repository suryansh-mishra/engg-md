package lld.m02.textiocharsetsandresourceownership;

import java.io.IOException;

/** Thrown when input exceeds a caller-chosen bound. A checked exception: the caller must decide. */
public final class TextLimitException extends IOException {

    private static final long serialVersionUID = 1L;

    public TextLimitException(String message) {
        super(message);
    }
}
