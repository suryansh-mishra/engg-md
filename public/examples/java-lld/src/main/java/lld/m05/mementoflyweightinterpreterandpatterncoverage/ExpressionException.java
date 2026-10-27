package lld.m05.mementoflyweightinterpreterandpatterncoverage;

/** Raised for malformed or oversized expressions and for unbound variables. */
public final class ExpressionException extends RuntimeException {
    public ExpressionException(String message) {
        super(message);
    }
}
