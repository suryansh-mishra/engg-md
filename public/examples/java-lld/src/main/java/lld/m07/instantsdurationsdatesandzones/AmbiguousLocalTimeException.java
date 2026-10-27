package lld.m07.instantsdurationsdatesandzones;

import java.time.DateTimeException;

/** The local date-time occurs twice in the zone (autumn overlap) and the caller asked for REJECT. */
public final class AmbiguousLocalTimeException extends DateTimeException {

    private static final long serialVersionUID = 1L;

    public AmbiguousLocalTimeException(String message) {
        super(message);
    }
}
