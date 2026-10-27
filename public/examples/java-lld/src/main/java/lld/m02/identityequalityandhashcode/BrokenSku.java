package lld.m02.identityequalityandhashcode;

/**
 * BROKEN ON PURPOSE: overrides {@code equals} but not {@code hashCode} in a way that
 * agrees with it. Here {@code hashCode} is a per-instance serial number, which makes the
 * inconsistency deterministic. (With the default {@code Object.hashCode} the failure is
 * almost always the same, but a hash collision could mask it.)
 */
public final class BrokenSku {

    private static int nextSerial = 0; // single-threaded demonstration

    private final String code;
    private final int serial = ++nextSerial;

    public BrokenSku(String code) {
        this.code = code;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof BrokenSku that && code.equals(that.code);
    }

    @Override
    public int hashCode() {
        return serial;
    }
}
