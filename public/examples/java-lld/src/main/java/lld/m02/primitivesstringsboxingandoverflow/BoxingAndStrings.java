package lld.m02.primitivesstringsboxingandoverflow;

/**
 * Boxing and string facts. Stateless and thread-safe. The identity comparisons here are the
 * <em>point</em>: they show why {@code ==} on references is not a value comparison.
 */
public final class BoxingAndStrings {

    private BoxingAndStrings() {}

    /** Identity comparison of two boxed values obtained by autoboxing the same int. */
    @SuppressWarnings("NumberEquality")
    public static boolean sameBoxedObject(int value) {
        Integer first = value;
        Integer second = value;
        return first == second; // identity; true only where valueOf returns a cached instance
    }

    public static boolean equalBoxedValues(int value) {
        Integer first = value;
        Integer second = value;
        return first.equals(second);
    }

    /** Unboxing a {@code null} reference throws {@link NullPointerException}. */
    public static int unbox(Integer boxed) {
        return boxed; // implicit boxed.intValue()
    }

    /** Both are equal by content; only one comes from the string literal pool. */
    public static boolean literalIsSameObjectAsNewString() {
        String literal = "ready";
        String constructed = new String("ready");
        return literal == constructed;
    }

    public static boolean literalEqualsNewString() {
        String literal = "ready";
        String constructed = new String("ready");
        return literal.equals(constructed);
    }

    /** {@code String} is immutable: concatenation returns a new object and leaves the old one. */
    public static String[] appendDoesNotModify(String original) {
        String appended = original.concat("!");
        return new String[] {original, appended};
    }

    /** UTF-16 code units, not user-perceived characters. */
    public static int codeUnits(String text) {
        return text.length();
    }

    public static int codePoints(String text) {
        return text.codePointCount(0, text.length());
    }

    /** {@code char} is a 16-bit unsigned integer, so it takes part in arithmetic. */
    public static char nextLetter(char letter) {
        return (char) (letter + 1);
    }
}
