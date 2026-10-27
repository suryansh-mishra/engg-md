package lld.m07.instantsdurationsdatesandzones;

import java.time.DateTimeException;

/** The local date-time does not exist in the zone: a spring-forward gap swallowed it. */
public final class NonexistentLocalTimeException extends DateTimeException {

    private static final long serialVersionUID = 1L;

    public NonexistentLocalTimeException(String message) {
        super(message);
    }
}
