package lld.m02.primitivesstringsboxingandoverflow;

/**
 * Small, self-contained numeric and text facts used by the lesson. Every method is a pure function
 * of its arguments; the class is stateless and thread-safe. It deliberately uses no collections,
 * lambdas or streams.
 */
public final class NumericFacts {

    private NumericFacts() {}

    /** {@code int} arithmetic wraps around silently (JLS 15.18.2). */
    public static int wrappingAdd(int left, int right) {
        return left + right;
    }

    /** The checked alternative: throws {@link ArithmeticException} on overflow. */
    public static int exactAdd(int left, int right) {
        return Math.addExact(left, right);
    }

    /** Money in minor units: add two amounts, failing loudly rather than wrapping. */
    public static long addCents(long left, long right) {
        return Math.addExact(left, right);
    }

    /** Integer division truncates toward zero; {@code %} takes the sign of the dividend. */
    public static int[] divideAndRemainder(int dividend, int divisor) {
        return new int[] {dividend / divisor, dividend % divisor};
    }

    /** Always non-negative for a positive modulus; the right tool for wrapping indexes. */
    public static int wrapIndex(int index, int length) {
        return Math.floorMod(index, length);
    }

    /** Narrowing {@code long} to {@code int} keeps only the low 32 bits. */
    public static int narrow(long value) {
        return (int) value;
    }

    /** The safe narrowing: fails instead of truncating. */
    public static int narrowExact(long value) {
        return Math.toIntExact(value);
    }

    /** {@code Integer.MIN_VALUE} has no positive counterpart, so its absolute value is negative. */
    public static int absoluteValue(int value) {
        return Math.abs(value);
    }

    /** True for the classic floating-point surprise: 0.1 + 0.2 is not exactly 0.3. */
    public static boolean pointOnePlusPointTwoEqualsPointThree() {
        return 0.1 + 0.2 == 0.3;
    }

    /** Subtraction-based comparison overflows for large operands. Do not write this. */
    public static int brokenCompare(int left, int right) {
        return left - right;
    }
}
